# Restore the demo data from a snapshot

Puts the demo's data volume back to the state of one of its snapshots, on a new volume, and keeps the old one until the end.

> **Never rehearsed.** When this was written (2026-12-28) no snapshot existed and the application did not run on the instance yet, so the [table of times](#times) is empty and the target of one hour (RTO) is not measured. The AWS and Terraform commands of steps 1 to 6, of dropping the new volume and of going back ran only against a local emulator, and the SQL only against a local PostgreSQL. Steps 7 to 9 have not run on the instance either. The commands of the cloud stack in steps 1, 7 and 8 ran on 2026-12-29 against a local copy of it, without the alerting service: a volume with accounts and movements in it, new files with the secrets, and two passwords changed since.

- **What comes back:** everything under `/var/lib/docker/volumes`, which is every database of the demo, all at the same instant.
- **What is lost:** whatever was written after that snapshot. The policy in `infra/terraform/demo/backup.tf` starts one at 07:00 and one at 19:00 UTC, up to an hour late, and keeps the last 14, which is seven days ([ADR 0006](../adr/0006-on-demand-demo-instance-behind-session-manager.md)).
- **What is undone with it:** sign-outs, password resets and changes to accounts or roles made after that snapshot. A session closed since then would open again, so step 7 signs everyone out. A password replaced since then is the old one again, so step 8 has it reset.
- **When not to use it:** if only the instance is broken, turn the demo off and on. The volume stays ([infra/terraform/README.md](../../infra/terraform/README.md#demo)).

## Before you start

- Terraform, the AWS CLI, `jq` and the Session Manager plugin, signed in as for any apply of the demo stack.
- One terminal from start to finish: the steps share shell variables. Ids stay in those variables; never paste a real one into this file, an issue or a pull request.
- Nobody else applies the demo stack meanwhile, and you apply it only where a step says so. In between, an apply could put the tags back on a volume set aside, or launch the demo on the wrong one.
- Write down the UTC time at which each step starts: `date -u +%FT%TZ`.
- Mind the clock: the instance stops by itself at 03:00 in São Paulo (06:00 UTC), whatever step you are in. `aws ec2 start-instances --instance-ids "$(terraform output -raw instance_id)"` brings it back with the same volume.

```sh
export AWS_REGION=us-east-1
cd infra/terraform/demo
terraform init -backend-config=../backend.hcl

changes() {
  terraform show -json "$1" \
    | jq -r '.resource_changes[] | select(.mode == "managed" and .change.actions != ["no-op"]) | "\(.address) \(.change.actions)"'
}

volume_in_state() {
  terraform show -json \
    | jq -r '.values.root_module.resources[] | select(.address == "aws_ebs_volume.data").values.id'
}
```

## 1. Turn the demo off

If the database still answers, note first who reset a password in the last seven days, because the new volume will not know. On the instance, as root (step 7 has the commands to get there):

```sh
cd /opt/vortex/infra/cloud
docker compose exec db psql -U postgres -d vortex_auth \
  -c "SELECT u.email, max(a.created_at) AS last_reset FROM auth.audit_logs a JOIN auth.users u ON u.id = a.user_id WHERE a.action = 'PASSWORD_RESET' AND a.created_at > now() - interval '7 days' GROUP BY u.email"
```

Then, back in the terminal of the stack:

```sh
terraform plan -var demo_enabled=false -out=off.tfplan
changes off.tfplan
```

The list must hold only the six resources that live and die with the instance, all as `delete`, or nothing when the demo is already off:

- `aws_instance.demo[0]` and `aws_volume_attachment.data[0]`;
- `aws_route53_record.origin[0]`;
- `aws_scheduler_schedule.nightly_stop[0]`, `aws_iam_role.nightly_stop[0]` and `aws_iam_role_policy.nightly_stop[0]`.

Then:

```sh
terraform apply off.tfplan
```

The instance has to go: it finds its data volume by the id it got at launch, so a restored volume needs a new instance. `/var/log/vortex-user-data.log` goes with it; copy it out first if it explains the failure.

If the volume itself is gone, the plan shows `aws_ebs_volume.data` as a `create`. Do not apply it, because it would make an empty volume: run only the first two lines of step 2, go on from step 3, and turn the demo off right after step 5.

## 2. Set the old volume aside

```sh
OLD_VOLUME=$(terraform output -raw data_volume_id)
ZONE=$(terraform output -raw availability_zone)
aws ec2 create-tags --resources "$OLD_VOLUME" --tags Key=Name,Value=vortex-demo-data-old
aws ec2 delete-tags --resources "$OLD_VOLUME" --tags Key=Backup
```

Without the `Backup` tag, Data Lifecycle Manager (DLM) stops managing the volume's snapshots: it takes no more of them, and it no longer deletes the oldest, which may be the one you need. The volume itself stays, untouched, until step 9.

## 3. Choose the snapshot

```sh
aws ec2 describe-snapshots --owner-ids self \
  --filters Name=tag:Backup,Values=vortex-demo-data \
  --query 'reverse(sort_by(Snapshots, &StartTime))[].[StartTime, SnapshotId, State, VolumeId, VolumeSize]' \
  --output table
```

The data is the one of `StartTime`, in UTC. Take the newest `completed` snapshot from **before** the damage, which is not always the newest of the list.

Look at the fourth column too, the volume that each snapshot came from. It should be `$OLD_VOLUME` in every row. Any other one is left over from an earlier restore: take it only if you know what that volume held.

```sh
SNAPSHOT=<snapshot-id>
```

## 4. Create the new volume

Same zone as the old one, and the same tags. `Backup` is the one the snapshot policy looks for: without it the new volume has no backup.

```sh
NEW_VOLUME=$(aws ec2 create-volume \
  --snapshot-id "$SNAPSHOT" --availability-zone "$ZONE" \
  --volume-type gp3 --encrypted \
  --tag-specifications 'ResourceType=volume,Tags=[{Key=Name,Value=vortex-demo-data},{Key=Backup,Value=vortex-demo-data},{Key=Project,Value=vortex},{Key=Stack,Value=demo},{Key=ManagedBy,Value=terraform},{Key=Repository,Value=caiocv18/vortex}]' \
  --query VolumeId --output text)
aws ec2 wait volume-available --volume-ids "$NEW_VOLUME"
aws ec2 describe-volumes --volume-ids "$NEW_VOLUME" \
  --query 'Volumes[0].[AvailabilityZone, Size, VolumeType, Encrypted, SnapshotId]' --output table
```

EBS loads each block from the snapshot the first time it is read, so expect the first queries in steps 7 and 8 to be slow.

From here on, giving up on this volume, for whatever reason, starts with [dropping it](#dropping-the-new-volume).

## 5. Swap the volume in the Terraform state

```sh
terraform state rm aws_ebs_volume.data
terraform import aws_ebs_volume.data "$NEW_VOLUME"
[ "$(volume_in_state)" = "$NEW_VOLUME" ] && echo swapped
```

Go on only after `swapped`: with the wrong volume still in the state, the plan of step 6 would look like one with a forgotten tag.

`state rm` only makes Terraform forget a volume: nothing is deleted in AWS, and the state bucket keeps the earlier versions of the state. `prevent_destroy` stays in the code all along: never remove it to get a plan through.

## 6. Launch an instance on the new volume

The queues are not part of the snapshot. A message left in `vortex-alerting-movimentos` may be about a movement made after it, which the restored database does not have and whose id it will give out again. The alerting service skips an id it has seen, so that message would silence the alert of a new movement. Look before launching:

```sh
ALERTING_QUEUE=$(terraform output -raw alerting_fila_url)
aws sqs get-queue-attributes --queue-url "$ALERTING_QUEUE" \
  --attribute-names ApproximateNumberOfMessages ApproximateNumberOfMessagesNotVisible
```

When it is not empty, empty it for good:

```sh
aws sqs purge-queue --queue-url "$ALERTING_QUEUE"
```

Then plan the launch:

```sh
terraform plan -var demo_enabled=true -out=restore.tfplan
changes restore.tfplan
```

The list must hold only the six resources of [step 1](#1-turn-the-demo-off), all as `create`. `aws_ebs_volume.data` may show up as `update` for two reasons, and the apply settles either one: `tags`, when one was forgotten in step 4, or `size` going up, when `data_volume_size_gb` was raised after the snapshot. Next to it the plan prints `final_snapshot`, a setting that exists only in Terraform and that an import leaves empty. **Anything else on the volume means stop.** A volume in the wrong zone would have to be replaced, and `prevent_destroy` makes that plan fail with `Instance cannot be destroyed`: [drop it](#dropping-the-new-volume) and repeat from step 4.

```sh
terraform apply restore.tfplan
```

## 7. First `/health` with 200

```sh
aws ssm start-session --target "$(terraform output -raw instance_id)"
```

On the instance, wait for the first boot to end and read its log. It must say `xfs found, mounting` and then `done`. `blank, formatting` means that the volume came up empty: stop, and [drop it](#dropping-the-new-volume).

```sh
sudo tail -f /var/log/vortex-user-data.log
```

Start PostgreSQL alone, as root (`sudo -i`), from the folder of the [cloud stack](../../infra/cloud/README.md). The instance is new, so the files with the secrets have to be written first:

```sh
cd /opt/vortex/infra/cloud
./render-env.sh
docker compose up -d --wait db
```

The restored database has the passwords of the day of the snapshot. If one of them changed in Parameter Store since then, the services cannot sign in to it, so set them all again. It does no harm when none changed:

```sh
docker compose exec db /docker-entrypoint-initdb.d/10-databases.sh
```

Sign everyone out before the authorization service starts. A refresh token lasts seven days, as long as the snapshots are kept, and one that was revoked after the snapshot is valid again in the restored database:

```sh
docker compose exec db psql -U postgres -d vortex_auth \
  -c 'UPDATE auth.refresh_tokens SET revoked = true WHERE revoked = false'
```

Start the rest of the application, still on the instance:

```sh
docker compose up -d --wait
until [ "$(curl -s -o /dev/null -w '%{http_code}' http://localhost:8080/health)" = 200 ]; do sleep 5; done
date -u +%FT%TZ
```

That time stops the clock of the RTO.

## 8. Check data from before the snapshot

A 200 proves that the application started, not that the data is there. Look for something you know was recorded before the snapshot:

```sh
docker compose exec db psql -U postgres -d vortex \
  -c 'SELECT id, data_movimento, produto_id, quantidade_movimentada FROM movimento_estoque ORDER BY id DESC LIMIT 5'
```

- The newest movement is older than the snapshot, leaving out any made since the launch. `data_movimento` is São Paulo time, three hours behind the UTC of `StartTime`.
- A movement you know from before the snapshot is there, with the same quantity.
- An account created before the snapshot signs in, which covers the authorization service's database.

If any of them fails, [drop the new volume](#dropping-the-new-volume), which turns the demo off. Then repeat from step 3 with an older snapshot, or [go back](#going-back).

If all of them pass, redo what the restore undid in the accounts. Whoever reset a password after the snapshot, from the list of step 1 and from the one of each volume dropped on the way, has the old one back and must reset it again right away. If the database did not answer for one of the lists, that is everyone. Changes to roles or accounts made since then have to be made again too.

## 9. Finish

1. Fill in the [table of times](#times) in a pull request, without ids.
2. After the next 07:00 or 19:00 UTC, plus an hour, check that the policy found the new volume:

   ```sh
   aws dlm get-lifecycle-policy --policy-id "$(terraform output -raw data_snapshot_policy_id)" \
     --query 'Policy.[State, StatusMessage]' --output text
   aws ec2 describe-snapshots --owner-ids self --filters "Name=volume-id,Values=$NEW_VOLUME" \
     --query 'Snapshots[].[StartTime, State]' --output table
   ```

3. Only then, and only if nobody needs the old data, delete by hand what no longer has an owner: the volume in `$OLD_VOLUME`, any volume named `vortex-demo-data-rejected`, and the snapshots of both, which DLM will never delete. Until then each volume costs about US$ 0.40 a month. There is no way back after this.

## Dropping the new volume

For when the volume of step 4 is not the one to keep, whether another snapshot comes next or the old volume.

1. If the application started on this volume, list who reset a password there, because no other volume will know: run the query of [step 1](#1-turn-the-demo-off) again, on the instance. Only a `last_reset` later than the start of step 6 counts, and if the database does not answer, that is everyone. Keep the list for step 8 or for [going back](#going-back).
2. If the demo is on, turn it off, with the plan and the apply of step 1. The instance mounts the volume it was launched with. With another one in the state, Terraform would stop it to swap the attachment and never start it again, and the first boot script would not run on the new one.
3. Take the volume, and any snapshot already made of it, out of the backup:

   ```sh
   aws ec2 create-tags --resources "$NEW_VOLUME" --tags Key=Name,Value=vortex-demo-data-rejected
   aws ec2 delete-tags --tags Key=Backup --resources "$NEW_VOLUME" $(aws ec2 describe-snapshots \
     --owner-ids self --filters "Name=volume-id,Values=$NEW_VOLUME" --query 'Snapshots[].SnapshotId' --output text)
   ```

With `Backup` still on it, the policy would go on taking snapshots of the wrong data, and in step 3 they would be the newest of the list. The volume is deleted by hand, in step 9 or after going back.

## Going back

Until step 9 the old volume, unless it was the one lost, holds its data as it was in step 1. If you stopped before step 2, there is nothing to go back from: turn the demo on as usual. If step 4 created a new volume, [drop it](#dropping-the-new-volume) first.

Then put the old volume in the state, however far the restore went. After a second try that stopped before its own step 5, the state still holds the volume dropped in the first one, and a plan would not show it: it lists the same changes for either volume. The commands are the same when the state already holds the old one:

```sh
terraform state rm aws_ebs_volume.data
terraform import aws_ebs_volume.data "$OLD_VOLUME"
[ "$(volume_in_state)" = "$OLD_VOLUME" ] && echo swapped
```

Go on only after `swapped`:

```sh
terraform plan -var demo_enabled=true -out=back.tfplan
changes back.tfplan
```

The list must hold the six `create` of step 6, and `aws_ebs_volume.data` as `update`, because `Name` and `Backup` come back to it (with `final_snapshot`, as in step 6). Look at the queue as in step 6, since a message about a movement made on the new volume is not about the old one. Then:

```sh
terraform apply back.tfplan
```

Follow step 7 from there, the sign-out included: a session closed while the new volume was in use is still open on the old one. Do not follow step 8, which describes a restored volume. With its query, check instead that:

- The newest movements are the last ones made before step 1. On this volume, being later than the snapshot is right.
- An account created before step 1 signs in.

The damage that led to the restore is still there, so a failure here may be that damage and not a wrong volume.

Going back also undoes what was done on the new volume. Whoever is on the list made when dropping it has the earlier password back and must reset it again right away. The list of step 1 does not matter here, because those resets are on the old volume. Movements, accounts and role changes made on the new volume have to be made again.

AWS does not say whether DLM takes the old volume's earlier snapshots back, so count them after two more runs. Volumes named `vortex-demo-data-rejected` and their snapshots are deleted by hand.

## Times

To be filled in at the first rehearsal, in UTC. Nothing here has been measured.

| Step | Start | End | Took |
|---|---|---|---|
| Decision to restore | | | |
| 1. Turn the demo off | | | |
| 2. Set the old volume aside | | | |
| 3. Choose the snapshot | | | |
| 4. Create the new volume | | | |
| 5. Swap the volume in the state | | | |
| 6. Launch the instance | | | |
| 7. First `/health` with 200 | | | |
| 8. Check the data | | | |

| Result | Target | Measured |
|---|---|---|
| RTO: from the decision to the first 200 | 1 hour | |
| RPO: from the snapshot's `StartTime` to the damage | 24 hours | |
