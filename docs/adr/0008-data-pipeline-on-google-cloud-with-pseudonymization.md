# 8. A Beam pipeline into BigQuery, across two Google Cloud projects, with pseudonymization

- **Status:** Accepted
- **Date:** 2026-11-16

## Context

Vortex publishes events, but nothing reads them for analysis. The inventory API publishes a movement event each time stock goes in or out (topic `vortex.movimento.estoque`), and the authorization service can publish account events (`vortex-user-events`: sign-up, sign-in, sign-out, password and e-mail changes), off by default. The next module turns those events into tables an analyst can query, on Google Cloud, without exposing who did what.

Facts that shaped the design, as of 2026-11-16:

- The only personal data in the system lives in the authorization service: usernames, e-mail addresses, IP addresses and user agents. Its events carry all four. The movement event carries the user in `userId`, which the API still leaves empty; the JWT principal that will fill it is the username.
- The movement event's date-times are `LocalDateTime` (no offset); the account events' are `OffsetDateTime`. Jackson writes a `LocalDateTime` as an ISO string, or as an array when `WRITE_DATES_AS_TIMESTAMPS` is on.
- The account events carry secrets of their own: the ids of password reset and e-mail verification tokens.
- The whole portfolio has a ceiling of US$ 10/month. A Google Cloud project without billing runs in the BigQuery sandbox: no Cloud Storage, and every table and partition expires in 60 days. A local file can still be loaded, one file per job.
- `WriteToBigQuery` needs a `gs://` temporary location, even on the DirectRunner.
- An organization created after 2024-05-03 forbids service account keys by default.
- A truncating load (`WRITE_TRUNCATE`, `bq load --replace`) and `CREATE OR REPLACE` drop the column policy tags of the table; an append keeps them.
- `google_bigquery_dataset_iam_*` rewrites the dataset's access list and drops its authorized views and datasets.
- Dataproc Serverless starts at 12 vCPU (a 4-core driver and two 4-core executors). A Cloud Composer environment bills by the hour for as long as it exists.
- Apache Beam 2.77.0 supports Python 3.12 on the DirectRunner and on Dataflow.

## Decision

- **Engine:** Apache Beam in Python, pinned to `apache-beam[gcp]==2.77.0` on Python 3.12, managed with uv (`data/pipeline`). The same code runs on the DirectRunner today and on Dataflow later.
- **Projects:** a Cloud Identity Free organization with a `vortex` folder and two projects, created by the `infra/terraform/gcp/data` stack, whose state lives in the same S3 bucket as the AWS stacks:
  - **ingestion** holds `vortex_raw` and `vortex_curated`, and the service accounts that write them;
  - **analytics** holds `vortex_analytics`, which has views only, and pays for the analysts' queries.
- **Layers:**
  - `vortex_raw` keeps the events as received, personal data in clear, with partitions dropped after 30 days. A column policy tag on the e-mail and IP columns arrives with billing.
  - `vortex_curated` keeps the same events pseudonymized.
  - `vortex_analytics` has four views, authorized on `vortex_curated` as a dataset (`target_types = ["VIEWS"]`): `v_movements`, `v_user_events`, `v_user_activity` (movements and logins per pseudonymous user) and `v_daily_sales` (no user at all). Each view names its columns one by one, so a column added to a curated table stays out of reach until a view names it.
- **Pseudonymization:** HMAC-SHA256 with a 32-byte key over the trimmed, lowercased value, bound to a purpose (`user`, `email`), as 64 hex characters. The username becomes `user_key` in both tables, so movements and logins still join; the e-mail becomes `email_key`; the IP address becomes its /24 (IPv4) or /48 (IPv6) network. The user agent, the session id, the user's UUID and the producer's free text stay in the raw layer. Each curated row records `hmac_key_version`.
- **Allowlists:** the curated record is built from a column allowlist, and the event's extra fields from an allowlist per event type (roles, methods, reasons). Token ids are dropped while parsing, at any depth, so they reach no table at all.
- **Key:** read by the workers when they start (`DoFn.setup`), never passed as a pipeline option, which Dataflow shows in its console. Locally it lives in `data/.env`, git-ignored and written by a script that never prints it; on Dataflow it will come from Secret Manager.
- **Validation:** a line that can't become a row goes to `quarantine/rejected.ndjson` with the reason; it keeps the original line, so it stays local, next to the raw layer.
- **Time:** every timestamp is stored in UTC with microseconds. A value without an offset is read in `--source_timezone` (`America/Sao_Paulo` for the inventory API); nanoseconds are cut to microseconds.
- **Loads:** always `WRITE_APPEND` with `CREATE_NEVER`; Terraform owns the tables, with `deletion_protection`. A rerun appends the same events again, and the views keep the newest copy of each `event_id`.
- **Access:**
  - `pipeline-launcher` has WRITER on `vortex_raw` and `vortex_curated` and runs jobs in the ingestion project;
  - `analyst-reader` has READER on `vortex_analytics` and runs jobs in the analytics project;
  - `dataflow-worker` exists with no role until the Dataflow block;
  - the operator acts as either account through impersonation (Token Creator), never through a key.

  Dataset grants go through `google_bigquery_dataset_access` with basic roles, which the API keeps as written. Data Access audit logs are on for every service in both projects.
- **Scenario A (now, no billing):** the DirectRunner writes one NDJSON file per table; `data/scripts/sandbox.sh load` appends them as `pipeline-launcher`, and `sandbox.sh prove` reads `v_user_activity` as `analyst-reader` and fails if that account can read a base table. Every query carries `maximum_bytes_billed`.
- **Scenario B (with billing):** the events land in a bucket, and Dataflow runs one `n1-standard-1` worker with a public IP, no autoscaling and `max_workflow_runtime_walltime_seconds=1800`, writing through `FILE_LOADS`. A US$ 5 budget publishes to a kill-switch that unlinks billing from the ingestion project.
- **CI:** `data.yml`, in the pattern of ADR 0001: `uv sync --locked`, Ruff, and pytest with branch coverage on the DirectRunner.

## Alternatives considered

- **Dataproc and Spark as the main engine.** Dataproc Serverless starts at 12 vCPU per batch, and the volume is a few thousand events. Dataflow with one worker costs cents per run and nothing between runs. Dataproc stays as one short batch, to compare.
- **Cloud Composer for orchestration.** An environment bills every hour it exists, far above the ceiling. Airflow runs locally in Docker with the Beam and Google providers.
- **A plain SHA-256 of the username.** Usernames are easy to guess, so a dictionary rebuilds the mapping. With HMAC, nobody without the key can.
- **Reversible tokenization (Cloud DLP or deterministic AEAD).** Nobody needs to get the username back from the analytics side, DLP is billed per gigabyte, and a reversible token is one more secret to guard.
- **One project with column-level security only.** The analyst would sit in the project that holds the raw data. Two projects keep separate IAM and billing boundaries, and the views are the only bridge.
- **`WriteToBigQuery` in scenario A.** It needs a `gs://` temporary location, and the sandbox has no Cloud Storage.
- **Service account keys.** Forbidden by the organization's baseline, and a key file is a long-lived secret on disk. Impersonation gives short-lived tokens and an audit trail.
- **Streaming from Pub/Sub.** It runs, and costs, all the time. A batch over landing files covers the analysis, which looks back over days.
- **The kill-switch on the analytics project.** That project holds views only; the ingestion project is where Dataflow spends.

## Consequences

- Under the LGPD, pseudonymized data is still personal data: whoever holds the key can link a pseudonym back to a person. The key is guarded like a password. Rotating it changes every pseudonym, and `hmac_key_version` tells which key produced each row.
- While both projects stay in the sandbox, every table and partition expires in 60 days. The next apply recreates the tables, and the runs are reloaded.
- Until billing allows the policy tag, the raw dataset's access list is the only barrier: just `pipeline-launcher` writes it, and no analyst account can read it.
- Any view created in `vortex_analytics` can read `vortex_curated`. Only Terraform creates views there; `analyst-reader` has READER only.
- An authorized dataset between two sandbox projects is not proven yet. If the sandbox refuses it, plan B is READER on `vortex_curated` for `analyst-reader` until billing; `sandbox.sh prove` then fails on purpose, because the analyst can read a base table.
- Reruns duplicate rows in storage; the views hide them.
- The killed Dataflow job of scenario B leaves temporary files behind, so the loads must stay idempotent and the temporary bucket has a lifecycle rule.
- Cost: nothing in scenario A (the sandbox gives 10 GB of storage and 1 TB of queries a month). Scenario B is capped by the budget and the kill-switch.

## Amendment (2026-11-23): what the sandbox expires, and the authorized dataset works

Two statements above were written before the first apply, and the sandbox proved both wrong on 2026-11-16.

- **Expiration** (Context, and the second Consequence). The tables themselves do not expire. Their partitions do, by event date: 30 days in the raw tables (`raw_retention_days`) and 60 in the curated ones. The datasets' default expirations and the four views expire on a fixed date, 2027-01-15. A sample therefore leaves the raw tables 30 days after its events happened, not after its load, so the fixtures dated 2026-11-10 to 12 would leave the view empty by mid-December. Two changes follow: `data/scripts/run-local.sh --rebase-to-today` shifts a sample so its newest event lands on the day of the run, and `sandbox.sh prove` fails when `v_user_activity` comes back empty, instead of passing on nothing. The sample itself is now captured from Kafka (`data/scripts/seed-api.sh` and `capture-kafka.sh`, into the git-ignored `data/landing/`); the test fixtures stay synthetic, because they carry the rejected lines the quarantine tests need.
- **Authorized dataset** (fifth Consequence). It works between two sandbox projects: as `analyst-reader`, `prove` read `v_user_activity` and was refused on `curated_movements` and `raw_user_events`. Plan B (READER on `vortex_curated`) was not needed.

## Amendment (2026-11-23): out of the sandbox, with a budget and a kill-switch

Scenario B starts with billing, so the cost guardrails come first, before any paid job. Facts checked on 2026-11-23 against the Google Cloud documentation and the source of the Terraform provider (8.12):

- Linking billing does not clear the sandbox's expirations, and a dataset's default changes only new tables. The tables themselves never had an expiration of their own (`bq show`, 2026-11-23); the datasets' defaults, the curated partitions (60 days) and the four views (2027-01-15) did. No 60-day ceiling is documented for the sandbox: 60 days is what it writes.
- Cloud Billing has no spend cap for BigQuery, Dataflow or Cloud Storage, and cost data arrives hours late. A budget alert by e-mail cannot be sent on demand: the first one comes with the first real cost.
- During a Free Trial, credits offset the cost, so a budget that includes them never alerts.
- A new organization enforces the legacy `iam.allowedPolicyMemberDomains`, which takes no exception per principal and refuses `billing-budget-alert@system.gserviceaccount.com`, the account that publishes a budget to Pub/Sub. The managed `iam.managed.allowedPolicyMembers` takes a list of principals.
- The official kill-switch sample grants `roles/billing.admin` on the billing account; the documentation of what unlinking requires contradicts itself (project roles only, in one table; project and billing account roles, in the summary).

Decisions:

- **Billing:** a Free Trial billing account inside the organization, linked to both projects through `billing_account`. Dataproc Serverless starts at 12 vCPU, above the trial's 8, so its batch needs the upgrade to a paid account, which keeps the remaining credit.
- **Budget:** `budget_amount` (US$ 5) a month on both projects, alerts at 50, 90 and 100% of the gross cost (`EXCLUDE_ALL_CREDITS`), sent to a Cloud Monitoring e-mail channel; the billing account's IAM recipients are off. Amounts are in the account's currency.
- **Kill-switch:** the budget publishes to a topic in the ingestion project, and a Python Cloud Run function (`data/kill-switch`, one instance at most, no retries) unlinks billing from that project once `costAmount` reaches `kill_switch_amount` (US$ 3). It reads the cost, not `alertThresholdExceeded`, because notifications arrive whether or not a threshold was crossed. Its account holds Project Billing Manager and Browser on the ingestion project, with no role on the billing account. Linking billing back is a deliberate `gcloud billing projects link`, not an apply: after an unlink the provider keeps `billing_account` in the state, so the plan shows no drift, and with billing off Cloud Storage refuses the plan's refresh anyway.
- **Domain restriction:** on the ingestion project only, the legacy constraint allows all and the managed one allows the organization's principal set plus the budget's publisher.
- **Expirations:** cleared by the stack: the datasets' defaults become null, the curated partitions and the views get an explicit 0 (the provider keeps the old value when those are left out). The raw partitions keep `raw_retention_days`.
- **The e-mail is proven** by a temporary 1-unit budget at 1% on the ingestion project (`email_test_budget`), removed after the first e-mail.

Alternatives considered:

- **`roles/billing.admin` for the function, as in the sample.** It could also unlink every other project of the account or change its users.
- **`allow_all` on the ingestion project, without the managed constraint.** Any outside account could then get a role there.
- **Clearing the expirations with `bq update` only.** The state would keep 2027-01-15, and the next update of a view would write it back.
- **A threshold rule at a few cents on the real budget, to prove the e-mail.** It would wait for the first paid job instead of the first cent.

Consequences:

- The analytics project keeps billing after a cut; it runs only the analysts' queries, inside BigQuery's free tier.
- An unlinked project stops its paid services, and resources may be deleted if billing stays off for long. A cut is investigated and undone within days.

Results (2026-11-23):

- **The account is in BRL.** The console offered no other currency, so `budget_amount` is R$ 25 and `kill_switch_amount` R$ 15, about US$ 5 and US$ 3 at roughly R$ 5 to the dollar (an approximate rate, not a pinned one). In Brazil the Free Trial opens only after a prepayment, which stays as the account's balance; until then the account is closed.
- **The minimal roles are enough.** A simulated notification at R$ 16 unlinked the ingestion project about 15 seconds after it was published, with Project Billing Manager and Browser only; one at R$ 1 was logged and left billing on.
- **Terraform does not see the cut.** The plan reported no changes with the project unlinked, so billing went back with `gcloud billing projects link`; the expirations stayed cleared and `data/scripts/sandbox.sh prove` passed again.
- **The expirations are gone.** After the apply, `bq show` reads no default on the curated and analytics datasets, no expiration on the curated partitions and the four views, and 30 days on the raw partitions.
- **The apply needs retries on a new project.** The managed domain constraint took about three minutes to admit the budget's publisher; the Cloud Functions build reads the source from a bucket Google creates on the first deploy (`gcf-v2-sources-<number>-<region>`), so the builder's read grant is a project role with a condition on the two source buckets; and the Org Policy API, like the Budget API, refuses user credentials without a quota project.

## Amendment (2026-11-24): the policy tag on the raw personal data, and the budget e-mail

The raw dataset's access list was the only barrier (third Consequence), and whoever passes it reads every e-mail and IP address. Facts checked on 2026-11-24 against the documentation, the provider's source (8.11) and the raw tables:

- `attributes` holds personal data: in 4 of the 8 `user.logged_in` rows, `details.sessionId` repeats `session_id`. No row held the user's e-mail, IP address or username there, but `details` is an open map.
- Writing a tagged column needs no role on the tag, and an append keeps the tag. Reading it needs Fine-Grained Reader, which neither Owner nor Organization Administrator carries; an authorized view does not get around it.
- The provider sends an empty tag for every column without one in the code, so a tag set outside Terraform does not last.
- Deleting a policy tag, or its taxonomy, also takes it off the columns.

Decisions:

- **One tag, `pii`, on every personal column of the raw layer,** not only the e-mail and IP columns first planned: in `raw_user_events`, `user_id`, `username`, `user_email`, `ip_address`, `user_agent`, `session_id` and `attributes`; in `raw_movements`, `user_id`, `session_id` and `metadata`. `attributes` and `metadata` are open text from the producers, and any field added there would otherwise be readable.
- **One list,** `data/policy_tags.json`, read by Terraform and by the proof; a test requires every column the schemas call personal data, and both open-text columns, to be in it. `data/schemas/` does not change: the tag is added in Terraform.
- **One reader:** Fine-Grained Reader for `operator_member` only. `pipeline-launcher` writes and is refused.
- **The taxonomy** `vortex-pii` is in the datasets' region and enforces access control; it and the tag have `deletion_policy = "PREVENT"`. Nothing of this exists in the sandbox.

Alternatives considered:

- **Proving the tag as `analyst-reader`.** The dataset already refuses it, so a missing tag would go unnoticed. `pipeline-launcher` is the account that only the tag can refuse.
- **Dropping `details.sessionId` in the parser.** It would not cover the rows already loaded, nor the next field of an open map.
- **Data masking.** Nobody needs a masked raw column: analysts read the pseudonyms of the curated layer.

Consequences:

- Any job that reads a tagged column needs Fine-Grained Reader: `SELECT *`, a copy from the raw tables, a `MERGE` that matches on `user_id`. The Dataflow load only appends, so it needs none.

Results (2026-11-24):

- **The tag refuses.** As `pipeline-launcher`, each of the 10 columns is refused by the policy tag and the remaining ones are readable (`SELECT * EXCEPT`); the operator reads the 10. `COUNT(*)` passes and `COUNT(user_email)` is refused. Before the apply the same proof failed, with the 10 columns readable.
- **No drift.** The schema change was two in-place updates, and the next plan reported no changes. Tag and schema went in two applies, so the second plan could show each column.
- **An append keeps the tag.** After a load of the fixtures as `pipeline-launcher`, the proof passed again.
- **The budget e-mail is proven.** `1% of budget reached`, for the temporary budget, arrived from `CloudPlatform-noreply@google.com` on 2026-11-24 at 07:04; that budget was then removed.

## Amendment (2026-11-25): the infrastructure of the Dataflow job

Scenario B gets its network, buckets, secret and grants before its first job. Facts checked on 2026-11-25 against the documentation and the source of Beam 2.77 and of the provider (8.11):

- Enabling the Compute API creates a default network, with SSH and RDP open, unless `compute.skipDefaultNetworkCreation` is enforced. The documentation only promises that for new projects.
- With Dataflow Shuffle, the default for batch, one worker needs no ingress rule; a custom VPC only needs the subnetwork.
- Beam leaves the NDJSON of `FILE_LOADS` in the temporary bucket even after a successful job: the raw rows, personal data in clear.
- A bucket keeps deleted objects for seven days (soft delete) unless it is turned off.
- `dataflow.worker` carries `storage.objects.get` and `create`, but neither `list` nor `delete`. Staging calls `storage.buckets.get`, which no object role carries.

Decisions:

- **Network:** the constraint goes on the `vortex` folder, and the Compute API depends on it. The network `vortex-dataflow` has one /28 subnetwork in `us-central1` and no firewall rule.
- **Buckets:** landing (the events, and `quarantine/<run id>/`) deletes after `raw_retention_days`; temp deletes after one day. Soft delete and versioning are off on both.
- **Quarantine:** on Dataflow it goes to the landing bucket instead of staying local (Validation, above). It keeps the original line, so no person or account of ours reaches it besides the launcher, the worker and the project's owner.
- **Key:** the secret `vortex-hmac-key` holds `data/.env` as it is, key and version together, so a version cannot label the wrong key. The operator adds it; Terraform never sees the value.
- **Submitter:** `pipeline-launcher`, with a custom role (create, get, list and cancel jobs, read messages and metrics), actAs on `dataflow-worker` only, and objects in the two buckets.
- **Worker:** `dataflow.worker`, `bigquery.jobUser`, WRITER on the two datasets, the secret, objects in temp, read on landing and write under `quarantine/` only (an IAM condition).

Alternatives considered:

- **A quarantine table.** Its line column would need the policy tag, and the sink would write one more table for a handful of lines.
- **A new key in Secret Manager.** Every pseudonym would change, and one person would show up as two.
- **`dataflow.admin` for the launcher, as one documentation page asks.** It also carries storage permissions on the whole project. `dataflow.developer`, the first choice, also updates running jobs and manages snapshots.

Consequences:

- `dataflow.worker` is a project role, so the worker can also read and create objects in the other buckets of the project, the kill-switch's source included. Every job runs reviewed code, and it cannot overwrite or delete there.
- An object is gone when it is deleted: there is no undo on these buckets.

Results (2026-11-25):

- **The constraint works on an existing project.** Right after the apply that enabled the Compute API, `vortex-dataflow` was the only network, with no firewall rule.
- **No drift.** One apply for the constraint, one for the rest (21 created, 2 descriptions updated), no retry; the next plan reported no changes, and `sandbox.sh prove` passed. A third one narrowed the grants SonarCloud flagged (`dataflow.developer` to the custom role, `objectAdmin` to `objectUser` on the temporary bucket), again without drift.
- **The service agents came with the APIs.** Dataflow's and Compute's have their roles in the project without a grant of ours. Enabling Compute also gave Editor to the Google APIs Service Agent (`<number>@cloudservices.gserviceaccount.com`), run by Google; `iam.automaticIamGrantsForDefaultServiceAccounts` does not cover it, and Terraform does not see it because the grants are per member. The default Compute account was created with no role.

## Amendment (2026-11-25): the Dataflow job

Scenario B runs. Facts read in the source of Beam 2.77 and in the documentation before the first job:

- The launcher's exit is not the end of the job: `wait_until_finish` raises while a job is still being cancelled, and Ctrl-C leaves the job running.
- A retried bundle of `FILE_LOADS` does not duplicate rows, but a new submission does, and the four loads are not atomic together.
- An option Beam does not know is only a warning, so a typo in the subnetwork would go unnoticed.

Decisions:

- **Sink:** with `--bigquery_project`, `WriteToBigQuery` in `FILE_LOADS`, `WRITE_APPEND` and `CREATE_NEVER`, without a schema, so the tables keep theirs and their policy tags. Without it, the local run still writes NDJSON. The quarantine path is built in code, under `quarantine/<run id>/`, because the worker can create objects in every bucket of the project.
- **Key:** `--hmac_secret` takes the name of the secret version, never the value. The worker reads it in `DoFn.setup`. A repeated or unknown line in the payload is refused, citing only the line number.
- **Submission:** `data/scripts/dataflow.sh run` prints the options, asks, and submits one job with fixed flags: one `n1-standard-1`, `--num_workers=1`, no autoscaling, a 30-minute limit. Its exit trap waits for a terminal state, cancels if it has to, records the job's configuration and empties the temporary bucket. It never resubmits.

Alternatives considered:

- **Cleaning when the launcher exits.** It would delete files of a job that is still writing.
- **A custom container or a Flex Template.** Neither is needed for a batch job submitted by hand; the wheel goes as `--extra_package`.

Consequences:

- A job that failed half way may have loaded some tables; the views keep the newest copy of each event, so a rerun completes the tables without duplicating what analysts see.
- The workers have public IP addresses, without any ingress rule.
- The temporary bucket holds personal data in clear during the job; afterwards it is emptied, and the one-day lifecycle rule covers a launcher that died.

Results (2026-11-25):

- **Two jobs ended in `JOB_STATE_DONE`**, in 5 min 2 s and 4 min 59 s, with one `n1-standard-1` each, run by `dataflow-worker` (Compute audit log) and submitted by `pipeline-launcher` (Dataflow audit log, first job). The custom role was enough: no permission was added.
- **Content.** Each run loaded 8, 8, 10 and 10 rows and quarantined 7 lines, and the curated rows equal the ones of a local run. `verify` fails with an unknown run id and with one local value changed.
- **Views do not move.** The four views had the same row count and SHA-256 before the first job, after it and after the second one.
- **The runtime limit works.** With 120 seconds, the service cut the job 154 seconds after it was created ("ran beyond its maximum time"); it ended in `JOB_STATE_CANCELLED`, the launcher exited 1, and no row nor quarantine file was written. The launcher raised while the job was in `JOB_STATE_CANCELLING`, so the wait in the script is needed. The limit is therefore not exact.
- **Temporary bucket empty** after each job, the cut one included; `clean` removed an object planted on purpose.
- **The worker and the tag.** `sandbox.sh prove` as `dataflow-worker`, with Token Creator granted to the operator for that run only, was refused on the 10 tagged columns. The grant was revoked and the policy compared with the one before.
- **`--max_num_workers=1` is ignored** by the service with autoscaling off: what limits the job is `--num_workers=1`.
- **Cost** not read yet: billing data arrives hours late.

## Amendment (2026-12-03): the Dataproc batch

The first Alternative kept Dataproc as "one short batch, to compare". It runs on Serverless for Apache Spark (formerly Dataproc Serverless). Facts checked on 2026-12-03 against the documentation and the source of the spark-bigquery connector:

- The smallest batch is a 4-core driver and two 4-core executors (cores take only 4, 8 or 16; at least two executors): 12 vCPU, above the Free Trial's 8. On the standard tier it costs US$ 0.06 per DCU-hour plus shuffle storage, billed per second with a one-minute minimum.
- Supported runtimes: 2.2 (the default; Spark 3.5.3, Java 17, Python 3.12) and 2.3 until 2027, 3.0 until 2027-01-31, and 4.0 (Spark 4.2.0, Java 25, Python 3.13, connector 0.46.0) until 2029-04-30. Runtime 4.0 counts DCU quota instead of the Compute Engine CPU quota, with no default documented, and runs on the premium tier unless `dataproc.tier=standard`.
- From runtime 3.0: a batch runs with the submitter's credentials unless it asks for `SERVICE_ACCOUNT`; there is no staging bucket; the Resource Manager API (`dataprocrm`) is required; a subnetwork must be given, and the service adds a system firewall policy to it that opens every port only between the batch's VMs, matched by secure tags it holds. Before 3.0 that rule was ours to write. The VMs have internal addresses only.
- `--ttl` stops a batch unconditionally, at 10 minutes at the least. What Ctrl-C does to a waiting `gcloud ... submit` is not documented.
- With `writeMethod=direct`, an append commits pending streams of the Storage Write API into the existing table: no load job, no truncation, the schema untouched. `createDisposition=CREATE_NEVER` does not guard that path: `df.write.save()` reaches the connector's V1 relation, which creates a missing table.
- Reading through the Storage Read API needs `bigquery.readsessions.*` on the project (`readSessionUser`, not grantable lower) and read on the table. A plain table read and a direct write start no BigQuery job.
- PySpark 3.5 runs only on Java 8, 11 or 17; Spark 4.2 adds 25. coverage.py does not see inside a Python UDF.

Decisions:

- **Where:** the ingestion project, where `vortex_curated` lives and the kill-switch acts.
- **What:** movements per day (America/Sao_Paulo), product and type: count, units, revenue, supplier cost and profit, over the newest copy of each `event_id` (the rule of the views). The job selects ten columns of `curated_movements` and never `user_key`, so no pseudonym reaches the aggregate.
- **Where to:** `vortex_spark.daily_product_movements`, a table Terraform owns, partitioned by `movement_date`, written by the connector with a direct append. Each batch appends a full snapshot tagged with its id in `run_id`. A dataset apart from `vortex_curated`, so the views authorized there never reach it.
- **Code:** `data/spark`, its own uv project on Python 3.13, `pyspark==4.2.0`, 100% line and branch coverage in Spark local mode. Only Spark SQL expressions, no UDF. The job reads the target's schema before writing and stops when the table is missing or its columns differ.
- **Runtime:** 4.0 on the standard tier, with `spark.dynamicAllocation.enabled=false`, two executors and 1 GiB per core, overhead included (3g of memory and 1g of overhead per 4-core node): the smallest batch, at 8.4 DCU. Spark 4.2 runs on the Java 25 already in the distro and on the CI runner.
- **Network:** a /28 subnetwork of its own in `vortex-dataflow`, with Private Google Access and no firewall rule of ours; the service's policy covers the traffic between the batch's VMs.
- **Identities:** the batch runs as a new `dataproc-worker` (`--user-workload-authentication-type=SERVICE_ACCOUNT`), with the node roles the Dataproc IAM page asks for (`dataproc.serverlessNode` and `dataprocrm.nodeServiceAgent`), `readSessionUser`, `dataViewer` on `curated_movements` only, WRITER on `vortex_spark` and read on the dependencies bucket. `pipeline-launcher` submits through a custom role (create, get, list, cancel and delete batches, get operations, list sessions), with actAs on `dataproc-worker` only.
- **Submission:** `data/scripts/dataproc.sh submit` packs the package as a zip (`--py-files` puts only `.zip`, `.egg` and `.jar` on `sys.path`), prints the batch, asks, and submits one batch with `--async` and `--ttl=10m`. Its exit trap cancels a batch that is not over, waits for a terminal state, records the batch with its approximate usage and empties the dependencies bucket. `verify` compares the rows with the same aggregate written in SQL.

Alternatives considered:

- **Runtime 2.2.** On the CPU quota, at a similar cost for 10 minutes, and on the CPU quota, but Spark 3.5 needs Java 17, absent from the distro, and before 3.0 the firewall rule and the staging bucket are ours.
- **Runtime 3.0.** Out of support in two months.
- **Reusing `dataflow-worker`.** It holds WRITER on the raw dataset, the HMAC key and the landing bucket, none of which the batch reads.
- **`roles/dataproc.worker` for the batch.** It carries object read, write and delete on every bucket of the project.
- **The indirect write.** It stages Parquet in a bucket and runs a load job, and the documentation does not say whether that load keeps column policy tags.
- **A weekly activity per user.** It would show a Spark join, but the aggregate would carry the pseudonym, still personal data under the LGPD.

Consequences:

- `dataprocrm.nodeServiceAgent` is filed among the service agent roles, whose description warns against granting them to other principals; the Dataproc IAM page asks for it on the account of a `SERVICE_ACCOUNT` workload, and that account runs only the reviewed batch.
- The project's DCU quota is 10 per region (read through the Service Usage API on 2026-12-04, after the apply). A quota DCU is 0.6 per vCPU plus 0.1 per GiB up to 8 GiB per vCPU, so the default highmem shape of 4.0 (31 GiB per 4-vCPU node, 16.5 DCU for three nodes) does not fit; 1 GiB per core does (8.4). Billing follows the same DCU: about US$ 0.08 for 10 minutes, plus shuffle storage.
- WRITER lets the batch create tables, in `vortex_spark` only.
- A second batch appends a second snapshot; readers filter the newest `run_id`.
- Spark cuts the scale of decimal(38,9) times a long to six places, so the job narrows the value to decimal(27,9) and the quantity to decimal(10,0) before multiplying: all nine places stay, for values up to 18 integer digits.
- `verify` compares a batch with the curated rows loaded before it started; partitions dropped later would still make an old batch differ.

Results (2026-12-04), four submissions, each fixing what the previous one showed:

- **Refused at create, at no cost.** Runtime 4.0 makes a starter BigLake Iceberg catalog (`standard-lh-catalog-us-central1`) the default Spark catalog and refused the batch without the Lakehouse API and `roles/biglake.admin` for the Dataproc service agent. `spark.sql.defaultCatalog=spark_catalog` opts out, as the documentation allows; the job never uses a catalog.
- **Cut by the ttl, US$ 0.033.** The VMs came up, but their node agent got a 403 from the metadata server for `dataproc-worker`'s token ("not allowed to be used on this VM"), with every grant the IAM page asks for in place. Service Account User and Token Creator on `dataproc-worker` for the Dataproc service agent, and Token Creator for the Compute service agent (what the documentation asks for an account of another project), cleared it on the next batch. Twenty minutes also passed, so IAM propagation is not ruled out as the cause.
- **Cut by the ttl, US$ 0.033.** The read session asked BigQuery for the ten columns only, `user_key` absent, and the aggregate was computed; then the direct write opened one stream per shuffle partition, 839 in nine minutes, and the ttl cut it before the commit. Nothing reached the table: uncommitted pending streams leave no rows. The aggregate now writes from one partition (`coalesce(1)`) and the session uses 4 shuffle partitions.
- **`SUCCEEDED` in 1 min 41 s, about US$ 0.003** (178.5 DCU-seconds and 21,000 GB-seconds of shuffle, at list price). `verify` read 13 rows for the batch's `run_id` and the same 13 from the SQL aggregate, with no difference either way. Afterwards no batch or session was active and the dependencies bucket was empty.
- **The ttl did its job twice:** each stuck batch was cancelled at 10 minutes ("Batch cancelled for exceeding TTL"), and the script waited for `CANCELLED`, recorded the usage and emptied the bucket. The estimates add up to about US$ 0.07 for the day; the billing report confirms it hours later.
- **No drift.** The apply created 19 resources and updated one description, then 3 grants; each following plan reported no changes.

## Amendment (2026-12-22): Beam 2.78.0

`data/pipeline` moves to `apache-beam[gcp]==2.78.0` (released on 2026-11-17), the first version that accepts Pillow 13. Beam 2.77.0 required `pillow<13`, so 43 Dependabot alerts on Pillow 12.3.0 had no fix to take, and the security update job failed on every new one. Facts checked on 2026-12-22 in the source of Beam 2.78.0:

- It supports Python 3.11 to 3.14. The worker image for Python 3.12 is published with Pillow 13.0.0 and still has google-cloud-secret-manager 2.30.0, so the floor of that dependency stays.
- No breaking change of the release reaches this pipeline: `dataflow.sh` names its own staging and temporary locations and never sets `--dataflow_endpoint`.
- Beam now caps `google-cloud-bigtable` below 2.48.0, so it goes down to 2.47.0. The pipeline does not use it.
- The Airflow image needs one override less: Airflow's 3.4.0 constraints already carry NumPy and Pillow versions that Beam 2.78.0 accepts, and only `google-cloud-bigtable` joins the list.

No Dataflow job has run on 2.78.0 yet, and the Airflow image was resolved with the new overrides but not rebuilt.

## Amendment (2026-12-28): the profit is computed from the unit values

The movement event carries the price (`valorVenda`) and the cost (`valorFornecedor`) of one unit, and its `lucro` should cover all of them. Until the fix of 2026-12-22 (#167, merged on 2026-12-24), the application took the cost of all the units away from the price of one. A sale of one unit came out right; with the application's margin of 35%, any other became a loss.

The pipeline loads the event as it comes, so `profit` is wrong in the rows of those sales, and every reader repeated it: `v_movements`, `v_daily_sales` through it, the Spark batch and the SQL of `dataproc.sh verify`. `verify` could not notice, because both sides summed the same column. The unit values and the quantity of those rows are right. The test fixtures already had the right profit, so no test of this pipeline noticed either. Read in BigQuery on 2026-12-28, over the newest copy of each event: 3 of the 14 movements were wrong, all of them sales of two units from a sample captured from Kafka before the fix (`seed-api.sh` sells two at a time). The recorded profit added up to a loss of 2,812.30; computed from the unit values, it is a gain of 3,330.20. The only Spark snapshot holds the same loss.

Decisions:

- **The readers compute it:** `(sale_value - supplier_value) * quantity`, in `v_movements`, in the Spark aggregate and in `verify`. `v_daily_sales` sums the profit of `v_movements`, so it needs no change. An entry has no sale value, so its profit is still null.
- **The Spark job selects nine columns** of `curated_movements`, no longer ten: `profit` stays out. Each value is cast to decimal(27,9) before the subtraction, and the difference is cast to it again before the product: without either cast, Spark drops the ninth decimal place.
- **The loaded rows stay as they are,** in both layers, and the schema of `curated_movements` says what its `profit` holds.
- **A test reads the SQL** of `bigquery.tf` and `dataproc.sh` and fails when either takes the raw column.

Alternatives considered:

- **Reloading the tables with the right value.** `WRITE_TRUNCATE` and `CREATE OR REPLACE` are forbidden here, because they drop the column policy tags.
- **An `UPDATE` of the curated rows.** It keeps the tags, but the rows would no longer be what the pipeline wrote from the events, and the operands are all in the row.
- **Computing it in the pipeline.** It would reach only the rows loaded from now on, and the events are right since the fix.

Consequences:

- The snapshots already in `vortex_spark.daily_product_movements` keep the wrong sum. The next batch appends a right one under its own `run_id`, and `verify` on an older batch now reports a difference if it holds such a sale.
- The views change in BigQuery only when the owner applies the stack: no workflow runs Terraform, and the tests read the SQL without running it in BigQuery. Until that apply, the views answer with the profit of the events.

## Amendment (2026-12-28): what the jobs cost

Two results above were left open: the cost of the Dataflow jobs, "not read yet" on 2026-11-25, and the billing report that would confirm the Dataproc estimate. Both were read on 2026-12-28 from the budget notifications in Cloud Logging (month to date, gross, in BRL), the usage of each batch in the Dataproc API and the public price catalog:

- **Dataproc: US$ 0.070 at list price, as estimated.** The three batches that ran add up to 3,767 DCU-seconds and 443,139 GB-seconds of shuffle. The month went from R$ 0.09 to R$ 0.63 in the early hours of 2026-12-05: R$ 0.54, about 19% above the same usage at the catalog's exchange rate (R$ 0.45, at R$ 6.52 to the dollar). The difference is not explained.
- **Dataflow: at most R$ 0.33.** The API no longer lists the three jobs, so the ceiling is all of November, which closed at that value.
- **With no job at all, about R$ 0.04 a day.** December stood at R$ 1.47 on 2026-12-28.
- **The guardrails are tighter than designed.** They were set at roughly R$ 5 to the dollar. At R$ 6.52, the budget of R$ 25 is US$ 3.83 and the kill-switch at R$ 15 is US$ 2.30, not US$ 5 and US$ 3. The amounts stay as they are.
- **A month can be read until the end of the next one:** Cloud Logging keeps the notifications for 30 days.

## References

- `data/pipeline/`: the pipeline, its tests and fixtures; `data/schemas/`: the table schemas, read by the tests and by Terraform; `data/policy_tags.json`: the tagged columns, read by both too.
- `data/scripts/`: key generation, the local run, the sandbox load and proof, the Dataflow job and the Dataproc batch.
- `data/spark/`: the PySpark aggregate and its tests; `data/schemas/spark_daily_movements.json`: its table.
- `infra/terraform/gcp/data/`: the organization folder, the projects, datasets, tables, views and service accounts.
- `data/README.md`: how to run it.
- [ADR 0001](0001-ci-per-service-with-paths-filter.md): the CI pattern `data.yml` follows.
