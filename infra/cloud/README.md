# Cloud stack

What the public demo runs on one `t4g.small` (2 vCPU, 2 GiB, arm64): three JVMs, PostgreSQL, the OpenTelemetry Collector and the gateway, with Docker Compose. The instance itself is Terraform ([infra/terraform/demo](../terraform/demo), [ADR 0006](../../docs/adr/0006-on-demand-demo-instance-behind-session-manager.md)), and its first boot leaves a clone of this folder in `/opt/vortex/infra/cloud`.

**State:** the stack runs and is tested on a development machine (`scripts/test-cloud-stack.sh`). It has not run on the instance yet, and the CloudFront route to it is written but off. [API route](../terraform/README.md#api-route) lists what has to be true before it opens. Two of those points are still missing here:

- the origin has a certificate. The gateway listens on port 443 but speaks plain HTTP for now, and CloudFront connects to it with TLS or not at all;
- the authorization image in `compose.yml` is new enough to keep the e-mail address of a visitor out of its log and its traces, which go to Grafana Cloud ([known limits](#known-limits)).

| File | What it is |
|---|---|
| `compose.yml` | The stack. The three images of this repository are at the top, by commit tag |
| `render-env.sh` | Writes `.env` and `keys/` from Parameter Store. Neither goes to git |
| `gateway.conf` | nginx: the routes under `/api`, the secret header of CloudFront and the access log |
| `initdb/10-databases.sh` | One database and one owner per service, and the read-only role `vortex_chat_ro` |
| `otelcol.yaml` | The collector: OTLP in, Grafana Cloud out |
| `user-data.sh` | The first boot of the instance |

## Parameters

`render-env.sh` reads these names under `/vortex/prd` and stops, naming every one that is missing or unusable, before it writes anything. Create the secrets as `SecureString`.

| Parameter | Value |
|---|---|
| `POSTGRES_PASSWORD` | superuser of the database |
| `VORTEX_AUTH_DB_PASSWORD`, `VORTEX_DB_PASSWORD`, `ALERTING_DB_PASSWORD`, `TURNWARD_DB_PASSWORD` | owner of `vortex_auth`, `vortex`, `vortex_alertas` and `turnward` |
| `VORTEX_CHAT_DB_PASSWORD` | `vortex_chat_ro` |
| `JWT_SECRET` | `JWT_SECRET` of the application service |
| `ORIGIN_VERIFY_SECRET` | value of the header `X-Origin-Verify`, the same that CloudFront sends |
| `AUTH_JWT_PRIVATE_KEY`, `AUTH_JWT_PUBLIC_KEY` | RSA pair of the authorization service, as PEM text (PKCS#8 and X.509) |
| `VORTEX_SNS_TOPICO_EVENTOS` | output `sns_topico_eventos_arn` of `infra/terraform/demo` |
| `GRAFANA_CLOUD_OTLP_ENDPOINT`, `GRAFANA_CLOUD_INSTANCE_ID`, `GRAFANA_CLOUD_API_TOKEN` | the same as in [infra/observability/.env.example](../observability/.env.example) |

The first eight are ours: `openssl rand -hex 32` each. The key pair needs a new one, never the local pair of a developer:

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out privateKey.pem
openssl pkey -in privateKey.pem -pubout -out publicKey.pem
```

## Run

On the instance, as root (`sudo -i`):

```bash
cd /opt/vortex/infra/cloud
./render-env.sh
docker compose up -d --wait
```

The containers come back by themselves when the instance stops and starts. A new instance mounts the same data volume, so it needs only the three commands above, and the parameters it finds must be the ones the database already has.

- **New release:** change the three image lines in `compose.yml`, in a pull request. Then `git pull` and `docker compose up -d --wait`.
- **New value in `.env`:** `./render-env.sh`, then `docker compose up -d --wait`, which recreates the containers whose environment changed. Not for a database password: the service would get the new one while the role keeps the old, so follow the next section.
- **New key pair:** `./render-env.sh`, then `docker compose up -d --wait --force-recreate auth app alerting`.
- **Change in `gateway.conf` or `otelcol.yaml`:** `git pull`, then `docker compose up -d --wait --force-recreate gateway otelcol`.

The last two need `--force-recreate` because Compose does not see a change inside a mounted file: a plain `up` reports success and changes nothing.

### A database that already exists

PostgreSQL runs `initdb/` only when its data directory is empty. After that, a new password, database or role needs the same script by hand. It creates what is missing, sets every password to the one in `.env` and puts the settings of `vortex_chat_ro` back:

```bash
./render-env.sh
docker compose up -d --wait db
docker compose exec db /docker-entrypoint-initdb.d/10-databases.sh
docker compose up -d --wait
```

`vortex_chat_ro` comes out of it able to connect to `vortex` and to read nothing: the application service's migrations grant it the views it may read. `POSTGRES_PASSWORD` is the exception, since the script does not touch the superuser: `docker compose exec db psql -U postgres -c '\password'`.

The missing privileges are what keeps `vortex_chat_ro` from writing. Its `default_transaction_read_only` and `statement_timeout` are not a lock: PostgreSQL lets every role change its own settings and password with `ALTER ROLE`, and has no privilege to take that away. A statement that gets past the chat's own checks could switch both off for every later session, with no warning, or change the password and lock the chat out, until the script runs again. So the chat has to send both settings when it connects (`options=-c default_transaction_read_only=on -c statement_timeout=2s`), which wins over what the role has stored. `NOTIFY` stays open for the same reason; its function form, `pg_notify`, is revoked.

## Network

The instance metadata answers with a hop limit of 1, so a container on a bridge network cannot read the instance role. `app` and `alerting` call AWS, so they run on the host's network. The gateway runs there too, to reach them.

| Service | Network | Listens on |
|---|---|---|
| `gateway` | host | every address, 443. The security group lets only CloudFront reach it |
| `app` | host | `127.0.0.1:8080` |
| `alerting` | host | `127.0.0.1:8082`, with no route in the gateway |
| `auth` | bridge | `127.0.0.1:8081` |
| `db` | bridge | `127.0.0.1:5432` |
| `otelcol` | bridge | `127.0.0.1:4318` |

The gateway answers 403 to a request without `X-Origin-Verify`. Then `/api/auth/` goes to `auth`, `/api/health` to the `/health` of `app`, and the rest of `/api/` to `app`. Everything else is a 404. The access log has the path without the query string. The trace headers of a visitor (`traceparent`, `tracestate` and `baggage`) stop here, so each request starts a trace of its own.

CloudFront puts the visitor's address at the end of `X-Forwarded-For`. The gateway takes that one, ignores what came before it, and passes it on alone. `auth` believes it because `TRUSTED_PROXIES` names the gateway's address on the bridge, and counts failed logins per visitor.

## Memory

The instance has about 1.9 GiB for everything. The limits of `compose.yml` add up to 1424 MiB and leave the rest to the system and to Docker. Each JVM has its heap, metaspace and code cache written there, so that the three fit its limit, and exits on an `OutOfMemoryError` for Docker to start it again.

Measured on 2026-12-29 with `scripts/test-cloud-stack.sh`, on an amd64 machine with 4 CPUs, in MiB of anonymous memory, the part the kernel can only move to swap. The profiles were the ones of `compose.yml`, `sqs` included, with both AWS clients calling a stand-in SNS and SQS over plain HTTP:

| Service | Limit | At rest | After use | In swap |
|---|---:|---:|---:|---:|
| `app` | 456 | 362 | 392 | 0 |
| `alerting` | 392 | 325 | 332 | 0 |
| `auth` | 280 | 216 | 232 | 0 |
| `db` | 144 | 21 | 34 | 0 |
| `otelcol` | 128 | 24 | 26 | 14 |
| `gateway` | 24 | 2 | 2 | 0 |
| Total | 1424 | 950 | 1018 | 14 |

The use was 400 reads, 8 at a time, then 20 sign-ins and 40 stock movements, one at a time. No container restarted or ran out of memory. The column does not count the shared buffers of `db`, 32 MiB at most. `docker stats`, which also counts the files in recent use, gives a total of 1221 MiB at rest and 1217 MiB after use; how much of that is files changes from run to run.

Not measured: the instance itself, with its arm64 images, 2 vCPUs and the credentials of its role, and a run of several hours.

- `alerting` is the tightest. Its classes take 134 MiB, because it carries the Kafka and the AWS clients, and its heap grows to the 96 MiB it may have. In two separate runs that called the stand-in over TLS, as AWS is called, it took 337 and 361 MiB, swap included. With a limit of 352 MiB it kept 19 to 30 MiB in swap.
- `app` had 145 MiB of classes in the second of those runs, so its metaspace may grow to 176 MiB.
- The collector runs on the core distribution. The contrib one never finished starting with 100 MiB: its binary is so large that the kernel kept dropping its pages and reading them back. The core one did the same for 24 seconds with 100 MiB, against 2 with 128, both with the binary out of the page cache, as after a boot. What it has in swap dates from that start. With this configuration it took 998 of 1000 requests, refused none (the other two came before its port opened) and queued 65 KB of the 4 MiB it may, with Grafana Cloud out of reach.
- `db` keeps nothing in swap in the table, which was taken before any large query. A query that fills the 64 MB of temporary files `vortex_chat_ro` may use left it with 26 to 35 MiB in swap, against 3 in a run with a limit of 176 MiB.
- Turnward does not fit in what is left. Its database is created here so that the data volume is ready for it.

## Test

```bash
scripts/test-render-env.sh   # render-env.sh against a stand-in aws; no Docker, also runs in the launcher check
scripts/test-cloud-stack.sh  # the whole stack, then removes it; needs Docker, about 2 GB of memory and 4 to 9 minutes
```

The second one runs the profiles of `compose.yml`. Without AWS credentials `app` and `alerting` stop while they start ([SNS and SQS](../docs/README-SQS.md)), so it points both at a stand-in SNS and SQS ([Moto](https://github.com/getmoto/moto)) and follows a stock movement from the API to the alert. The real topic and queues, the instance role that opens them and their policies will be proven only on the instance.

## Known limits

- No e-mail leaves the demo: there is no SMTP server, and the security group opens only port 443 out. "Forgot my password" answers as usual and nothing arrives.
- **"Forgot my password" writes the visitor's e-mail address to the log** of the authorization image pinned in `compose.yml`, once when it tries to send and again when it fails, and the collector sends that log to Grafana Cloud. The reset token stays out of it. The same image attaches the exception of a malformed request to the trace, with the piece of the body that the parser refused, which can be an address or a password. The code does neither since 2026-12-29, so this limit goes when the tag moves to an image built after that.
- The alerting service has no route in the gateway, so its rules and alerts are reachable only from the instance.
