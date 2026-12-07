# Local Airflow

Apache Airflow 3.4 in Docker for the data module ([ADR 0008](../../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md): Cloud Composer bills by the hour, so the orchestrator runs locally). It uses the LocalExecutor instead of the official Celery stack (Redis, worker and Flower need about 4 GB), so it fits the 6 GB WSL VM next to the light Vortex and Kafka.

| Service | Role | Memory limit |
|---|---|---|
| `airflow-postgres` | Metadata database (Postgres 16, no published port: 5432 belongs to `vortex-auth-db`) | 256 MB |
| `airflow-apiserver` | UI and REST API on `http://localhost:8090` (8080 belongs to the main backend), 1 worker | 768 MB |
| `airflow-scheduler` | Scheduler and LocalExecutor, `parallelism` 4; every task runs here | 1536 MB |
| `airflow-dag-processor` | Parses `dags/` | 384 MB |
| `airflow-triggerer` | Deferrable tasks | 256 MB |
| `airflow-init` | Migrates the database, hands `logs/`, `data/raw`, `data/warehouse` and `data/artifacts` to `AIRFLOW_UID` and creates the pool `duckdb_writer` (1 slot), then exits | none |

The image (`Dockerfile`, `airflow-local:3.4.0`, 3.6 GB) is `apache/airflow:3.4.0-python3.12` plus the Amazon, Apache Kafka, Apache Beam 6.3.1 and Google 22.8.0 providers, installed with Airflow's 3.4.0 constraints. Those constraints were cut for `apache-beam==2.78.0rc1`, while `data/pipeline` pins `apache-beam[gcp]==2.77.0`; `constraint-overrides.txt` swaps that line and the five that break Beam 2.77.0 for the versions in `data/pipeline/uv.lock`, and the build ends in `pip check`. On top of that, the image carries pytest (for `tests/`) and venvs of their own at `/opt/dbt-venv` (dbt-duckdb) and `/opt/soda-venv` (Soda Core 4), installed from the hash-locked `data/dbt/requirements.txt` and `data/soda/requirements.txt` (the `dbt` and `soda` build contexts of the compose file), plus DuckDB's `excel` extension in `/opt/duckdb-extensions`, so no run downloads it.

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

## retail_ingest

Loads Online Retail II (UCI dataset 502, CC BY 4.0) into the DuckDB warehouse with the dbt project [data/dbt/vortex_dw](../dbt/vortex_dw/README.md):

| Task | What it does | Pool |
|---|---|---|
| `download_retail_zip` | Downloads the zip into `data/raw/` unless the one there has the pinned SHA-256, refuses any other file, extracts only `online_retail_II.xlsx` and emits the Asset `retail_raw` | `default_pool` |
| `dbt_build` | `dbt build` (bronze, prata, ouro and their tests) from `/opt/dbt-venv`, writing `data/warehouse/vortex_dw.duckdb` | `duckdb_writer` |
| `soda_scan` | Soda Core contract `data/soda/checks.yml` on `ouro.vendas_semanais`, read-only, from `/opt/soda-venv`; a failed check fails the task | `duckdb_writer` |
| `dbt_docs` | `dbt docs generate --static`, copied to `data/artifacts/dbt-docs/index.html` (opens from the file, lineage bronze to ouro included), then emits the Asset `retail_ouro` | `duckdb_writer` |

DuckDB takes one writer per file and refuses a reader while a writer holds it, so every task that opens the warehouse runs in `duckdb_writer`, whose single slot airflow-init creates. The containers see only `data/raw`, `data/warehouse`, `data/artifacts`, `data/dbt` and `data/soda` (read-only), as bind mounts: `data/.env` holds the pipeline's HMAC key. Create the three git-ignored folders before the first `up`, or Docker creates them as root:

```bash
mkdir -p ../raw ../warehouse ../artifacts
curl -s -X POST localhost:8090/api/v2/dags/retail_ingest/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

Measured on 2026-12-07: the first green run with bronze and prata took about 1 minute (download 21 s, `dbt build` 37 s with 32 nodes) and peaked at 768 MiB in the scheduler container; the full DAG, with the zip already in `data/raw`, took 48 s (`dbt build` 29 s with 63 nodes, Soda 2 s with 12 checks, docs 5 s) and peaked at 939 MiB. Hence the scheduler limit went from 768 MB to 1536 MB. An existing `.env` keeps its own `AIRFLOW_SCHEDULER_MEM`: raise it there.

## Tests

The DAG integrity tests (`tests/`: every DAG imports with no error and only uses known pools, the shape of `retail_ingest`, the download's checksum and extraction) run inside the image, with no metadata database:

```bash
docker compose run --rm --no-deps --entrypoint "" airflow-scheduler python -m pytest /opt/airflow/tests -q -p no:cacheprovider
```

They run locally only: the DAG CI comes in phase 2.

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
