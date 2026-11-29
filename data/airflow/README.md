# Local Airflow

Apache Airflow 3.4 in Docker for the data module ([ADR 0008](../../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md): Cloud Composer bills by the hour, so the orchestrator runs locally). It uses the LocalExecutor instead of the official Celery stack (Redis, worker and Flower need about 4 GB), so it fits the 6 GB WSL VM next to the light Vortex and Kafka.

| Service | Role | Memory limit |
|---|---|---|
| `airflow-postgres` | Metadata database (Postgres 16, no published port: 5432 belongs to `vortex-auth-db`) | 256 MB |
| `airflow-apiserver` | UI and REST API on `http://localhost:8090` (8080 belongs to the main backend), 1 worker | 768 MB |
| `airflow-scheduler` | Scheduler and LocalExecutor, `parallelism` 4 | 768 MB |
| `airflow-dag-processor` | Parses `dags/` | 384 MB |
| `airflow-triggerer` | Deferrable tasks | 256 MB |
| `airflow-init` | Migrates the database and hands `logs/` to `AIRFLOW_UID`, then exits | none |

The image (`Dockerfile`, `airflow-local:3.4.0`, 3.6 GB) is `apache/airflow:3.4.0-python3.12` plus the Amazon, Apache Kafka, Apache Beam 6.3.1 and Google 22.8.0 providers, installed with Airflow's 3.4.0 constraints. Those constraints were cut for `apache-beam==2.78.0rc1`, while `data/pipeline` pins `apache-beam[gcp]==2.77.0`; `constraint-overrides.txt` swaps that line and the five that break Beam 2.77.0 for the versions in `data/pipeline/uv.lock`, and the build ends in `pip check`.

## Run

Kafka from `start-vortex.sh -m kafka` is reachable as `kafka:19092` on the `vortex-simple` network, which the launcher creates; the host is `host.docker.internal`. Start the Vortex once first, so the network exists.

```bash
cd data/airflow
sed -e "s/^AIRFLOW_UID=.*/AIRFLOW_UID=$(id -u)/" \
    -e "s/^AIRFLOW_POSTGRES_PASSWORD=.*/AIRFLOW_POSTGRES_PASSWORD=$(openssl rand -hex 24)/" \
    -e "s/^AIRFLOW__API_AUTH__JWT_SECRET=.*/AIRFLOW__API_AUTH__JWT_SECRET=$(openssl rand -hex 32)/" \
    .env.example > .env                                               # once; without it logs/ belongs to root
docker compose up -d --build                                       # first build takes a few minutes
docker compose ps                                                  # every service healthy, airflow-init exited 0
```

Open `http://localhost:8090`. The simple auth manager lets every visitor in as admin, so this setup is for local use only. Trigger `hello` from the UI, or:

```bash
curl -s -X POST localhost:8090/api/v2/dags/hello/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

Stop it with `docker compose down` (add `-v` only to drop the metadata database). The containers are named `airflow-*` on purpose: `start-vortex.sh --stop` removes every container whose name contains `vortex`, and leaves these running.

Do not start it together with the observability stack (`infra/docker/docker-compose.observabilidade.yml`, about 1.4 GB): the three no longer fit in the VM.

## Measured memory

2026-11-29, WSL VM with 5928 MB, `./start-vortex.sh --modo leve -e dev -m kafka --no-interaction` plus this stack, idle after a green `hello` run (`docker stats --no-stream` and `free -m`):

| What | Memory |
|---|---|
| `airflow-apiserver` | 303 MB |
| `airflow-scheduler` | 382 MB |
| `airflow-dag-processor` | 224 MB |
| `airflow-triggerer` | 135 MB |
| `airflow-postgres` | 61 MB |
| **Airflow total** | **1105 MB** |
| Light Vortex with Kafka (2 JVMs, `vortex-kafka-simple`, `vortex-auth-db`, `vortex-static`) | 939 MB |
| VM available (`free -m`) | 3176 MB (before Airflow: 4098 MB) |

The snapshot is idle memory, not a peak under load: each running task adds a process under the scheduler, up to `AIRFLOW__CORE__PARALLELISM`.

## Settings

Everything tunable lives in `.env` (copied from `.env.example`, git-ignored): `AIRFLOW_UID`, `AIRFLOW__API__WORKERS` (`[api] workers`), `AIRFLOW__CORE__PARALLELISM`, the metadata database password, the JWT secret of the execution API and one memory limit per service.
