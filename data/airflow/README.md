# Local Airflow

Apache Airflow 3.4 in Docker for the data module ([ADR 0008](../../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md): Cloud Composer bills by the hour, so the orchestrator runs locally). It uses the LocalExecutor instead of the official Celery stack (Redis, worker and Flower need about 4 GB), so it fits the 6 GB WSL VM next to the light Vortex and Kafka.

| Service | Role | Memory limit |
|---|---|---|
| `airflow-postgres` | Metadata database (Postgres 16, no published port: 5432 belongs to `vortex-auth-db`) | 256 MB |
| `airflow-apiserver` | UI and REST API on `http://localhost:8090` (8080 belongs to the main backend), 1 worker | 768 MB |
| `airflow-scheduler` | Scheduler and LocalExecutor, `parallelism` 4; every task runs here | 1536 MB |
| `airflow-dag-processor` | Parses `dags/` | 512 MB |
| `airflow-triggerer` | Deferrable tasks | 384 MB |
| `airflow-init` | Migrates the database, hands `logs/`, `data/raw`, `data/warehouse` and `data/artifacts` to `AIRFLOW_UID` and creates the pool `duckdb_writer` (1 slot), then exits | none |

The image (`Dockerfile`, `airflow-local:3.4.1`, 4.4 GB) is `apache/airflow:3.4.1-python3.12`, which already brings the Amazon and Google 23.1.0 providers, plus the Apache Kafka and Apache Beam 6.3.2 providers, installed from the hash-locked `requirements.txt` ([Dependencies](#dependencies)) at the versions of Airflow's 3.4.1 constraints. Five of those constraints break the `apache-beam[gcp]==2.78.0` that `data/pipeline` pins; `constraint-overrides.txt` swaps them for the versions in `data/pipeline/uv.lock` and pins Beam itself, and the build ends in `pip check`. On top of that, the image carries pytest (for `tests/`) and venvs of their own at `/opt/dbt-venv` (dbt-duckdb) and `/opt/soda-venv` (Soda Core 4), installed from the hash-locked `data/dbt/requirements.txt` and `data/soda/requirements.txt` (the `dbt` and `soda` build contexts of the compose file), plus DuckDB's `excel` extension in `/opt/duckdb-extensions`, so no run downloads it.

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

DuckDB takes one writer per file and refuses a reader while a writer holds it, so every task that opens the warehouse runs in `duckdb_writer`, whose single slot airflow-init creates. The containers see only `data/raw`, `data/warehouse`, `data/artifacts`, `data/dbt`, `data/soda` (read-only), `data/common/src` (read-only), `data/pipeline/src` (read-only) and `data/pipeline/tests/fixtures` (read-only), as bind mounts: `data/.env` holds the pipeline's HMAC key. Create the three git-ignored folders before the first `up`, or Docker creates them as root:

```bash
mkdir -p ../raw ../warehouse ../artifacts
curl -s -X POST localhost:8090/api/v2/dags/retail_ingest/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

Measured on 2026-12-07: the first green run with bronze and prata took about 1 minute (download 21 s, `dbt build` 37 s with 32 nodes) and peaked at 768 MiB in the scheduler container; the full DAG, with the zip already in `data/raw`, took 48 s (`dbt build` 29 s with 63 nodes, Soda 2 s with 12 checks, docs 5 s) and peaked at 939 MiB. Hence the scheduler limit went from 768 MB to 1536 MB. An existing `.env` keeps its own `AIRFLOW_SCHEDULER_MEM`: raise it there.

## retail_carga

Sends a slice of the gold layer through the Vortex API, as a client would, and proves one event per movement in `vortex.movimento.estoque`. The slice is the 200 best-selling products of the last 8 weeks of the dataset: per product and week, one `SAIDA` with the units sold and one `ENTRADA` with the units returned, plus a synthetic `ENTRADA` at the start of the week that keeps the stock at 11 or more (at 10 the application raises an alert on every movement). The code is [data/common](../common), mounted read-only.

| Task | What it does | Pool |
|---|---|---|
| `carregar` | Opens or resumes the load, creates the types and products, posts the movements and compares ids, quantities and stock with the API; from `/opt/dbt-venv`, which has DuckDB | `duckdb_writer` |
| `conferir_eventos` | Reads the topic from `kafka:19092` without joining a group and fails on a missing, repeated or different event; from Airflow's own Python, which has `confluent-kafka` | `default_pool` |

It needs the Vortex up with `-m kafka`, the warehouse of `retail_ingest` and a user of its own, which a script signs up once, writing its random password to `.env`:

```bash
../scripts/create-retail-loader.sh && docker compose up -d airflow-scheduler
curl -s -X POST localhost:8090/api/v2/dags/retail_carga/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
```

The params are `vortex_base_url`, `vortex_auth_url`, `n_produtos` and `n_semanas`. The API takes an `Idempotency-Key` for a movement, not for a type or a product, and the load does not send it. How it stays idempotent without one:

- The schema `carga` of the warehouse freezes the whole plan when a load opens. Each movement is committed as `PENDENTE` before its POST and as `ENVIADO` with the id of the 201, so a second run posts nothing.
- A run that died, or a POST that lost its answer, leaves one `PENDENTE`. The next run looks for it in the API by product, type and quantity, and only sends it when it is not there 90 s after the POST (without a broker the API holds the movement for 60 s before recording it); two candidates fail the run.
- The light mode recreates its H2 on every start: when no product of the load is in the API, the run opens a new load. When only some are there, or the API has a load that the warehouse does not know, it fails.

No task retries on its own (five failed logins in 15 minutes block the user): trigger the DAG again. Two limits: a single load may run at a time, and the API stamps each movement with the current time, so the 8 weeks order the load but do not show up in the reports by period.

Measured on 2026-12-15: 200 products and 3463 movements (1572 sales, 319 returns and 1572 replenishments), 3463 events and 172 s for a new load, 8 s for a second run with no POST. A load killed between a 201 and its ledger write resumed without a duplicate.

## vortex_events

Runs the Beam pipeline of [data/pipeline](../README.md) on the DirectRunner over its own test fixtures, with local output only: no Google Cloud project, no credential and no Vortex. The code and the fixtures are mounted read-only, and `apache-beam[gcp]==2.78.0`, the version that `data/pipeline` pins, is already in the image.

| Task | What it does | Pool |
|---|---|---|
| `rodar_pipeline` | `python -m vortex_pipeline --runner=DirectRunner` in Airflow's own Python: one NDJSON file per table and `quarantine/rejected.ndjson`, in `data/artifacts/vortex-events/<run>/` | `default_pool` |
| `conferir_saida` | Fails when one of the four tables is missing, empty or short of a row, or when the quarantine does not hold the seven lines of the fixtures that must be rejected, each with its reason | `default_pool` |

```bash
curl -s -X POST localhost:8090/api/v2/dags/vortex_events/dagRuns -H 'Content-Type: application/json' -d '{"logical_date":null}'
wc -l ../artifacts/vortex-events/*/*.ndjson
```

- **Folder name:** the run id with `:` and `+` replaced by `-`. A run triggered with `"logical_date":null`, as above, has no logical date to name it after.
- **HMAC key:** a new one in every run, created in the shell of the task and never written or printed. The fixtures are synthetic, so nobody has to link those pseudonyms back, and `data/.env` stays out of the containers. The pseudonyms of two runs do not match.
- **Prism:** Beam hands the DirectRunner's work to this Go runner, which the first run in a new container downloads from the Apache Beam GitHub releases into `~/.apache_beam` (a 26 MB zip, 67 MB unpacked). When the download fails, Beam falls back to its Python runner and the run still ends green.
- **Environment:** the download is not pinned by hash, so of the environment of the scheduler the command gets only `PATH` and `HOME`, never the JWT secret, the password of the metadata database or the login of `retail_carga`. That is no sandbox: Prism still runs in the container of the scheduler, as the same user.

Measured on 2026-12-29, thirteen runs in three new containers: 13 to 80 s each, the slower ones on a busy machine. Downloading and unpacking Prism took 3.5 s, so its cache has no volume of its own. The scheduler container had about 270 MiB idle and peaked at about 550 MiB in the first run and at 838 MiB at most, below its limit of 1536 MB; in a series of eight runs the peak levelled off at about 800 MiB from the fourth on. A run at the same time as `retail_ingest` (939 MiB on its own) was not measured: trigger one after the other.

**What the load into BigQuery still needs.** It is not here because it would hand a credential and the real HMAC key to the scheduler, where the tasks of every DAG run, to load synthetic rows that `data/scripts/sandbox.sh load` already loads from the host. A task for it needs:

- the `gcp/data` stack applied, and its project id and `pipeline-launcher` e-mail in the environment of the scheduler;
- the operator's Application Default Credentials mounted read-only, to impersonate `pipeline-launcher` (the organization forbids service account keys);
- the real HMAC key: with a throwaway one, the new rows would not join the ones already in the tables;
- a real sample as the input: the partitions expire by event date (30 days raw, 60 curated), and the fixtures are from November 2026;
- a parameter that is off by default and no retry, because every load appends.

## Tests

The tests (`tests/`) check the integrity of the DAGs (every DAG imports with no error, declares its owner and its `retries` and only uses known pools, the shape of `retail_ingest`, `retail_carga` and `vortex_events`, the download's checksum and extraction) and run `hello` and `vortex_events` from start to finish with `dag.test()`; a second run of the pipeline, over fixtures with a line less, has to fail the check. They use a throwaway SQLite and a throwaway output folder, never the metadata database or the artifacts of the stack. Inside the image:

```bash
docker compose run --rm --no-deps --entrypoint "" airflow-scheduler python -m pytest /opt/airflow/tests -q -p no:cacheprovider
```

That command skips the entrypoint of the image, so the home folder is `/`, where Beam cannot store Prism: there `vortex_events` runs on Beam's Python runner. In CI and in the stack it runs on Prism.

In CI, the `data-airflow` job of `data.yml` runs the same suite on the hash-locked packages, after Ruff with the rules of `ruff.toml` (the `AIR` ones refuse what Airflow 3 removed or deprecated). It does not build the image: a change to the `Dockerfile` or to `docker-compose.yaml` still needs `docker compose build` and the command above.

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

Everything tunable lives in `.env` (copied from `.env.example`, git-ignored): `AIRFLOW_UID`, `AIRFLOW__API__WORKERS` (`[api] workers`), `AIRFLOW__CORE__PARALLELISM`, the metadata database password, the JWT secret of the execution API and one memory limit per service. An existing `.env` keeps the limits it was created with: set `AIRFLOW_DAG_PROCESSOR_MEM=512m` and `AIRFLOW_TRIGGERER_MEM=384m` there, as in `.env.example`, because the healthcheck of both runs inside that memory.

## Dependencies

`requirements.in` holds the top-level packages and `requirements.txt` is compiled from it with hashes; the image installs it with `--require-hashes --only-binary :all:`. After a change to `requirements.in` or `constraint-overrides.txt`, compile it again with [uv](https://docs.astral.sh/uv/) 0.13 and rebuild the image:

```bash
../scripts/lock-airflow.sh && docker compose up -d --build
```

The script reads the constraints of the Airflow release pinned in `requirements.in`. A few packages have no constraint there (`google-cloud-sql`, for example): they keep the locked version until the script runs with `--upgrade-package <name>`. The `data` workflow runs the script as well, and fails when the lock does not match `requirements.in` and `constraint-overrides.txt`.

To move to another Airflow:

1. Read its release notes, and compare its official compose file (`https://airflow.apache.org/docs/apache-airflow/<release>/docker-compose.yaml`) with the one of the release in use: `docker-compose.yaml` derives from it.
2. Change the base image in the `Dockerfile`, the image tag in `docker-compose.yaml` and, in `requirements.in`, the release and the two pinned providers, with the versions in the constraints of the new release (`https://raw.githubusercontent.com/apache/airflow/constraints-<release>/constraints-3.12.txt`).
3. Run the script. When it stops with "No solution found", a constraint of the new release breaks Beam: add the package it names to `constraint-overrides.txt`, at the version in `data/pipeline/uv.lock`, and run it again.
4. Run it once without each of the older overrides, except `apache-beam`, and drop the ones it no longer needs: they only hold a package back.
5. When the lock moved `confluent-kafka`, change its pin in `data/common/pyproject.toml` as well and run `uv lock` there.
6. Find the texts that still name the old release (`git grep -nF <old release>`): comments and both READMEs, which also carry the provider versions and the numbers below.
7. Rebuild with `docker compose up -d --build` and run the [tests](#tests). The old image stays on the disk until `docker image rm airflow-local:<old release>`.

The build stops when the lock is for another release than the base image. An existing metadata database needs nothing by hand: `airflow-init` runs `airflow db migrate` before the other services start. It goes on even when that fails, so read `docker compose logs airflow-init` after the first start.

- **What the hashes cover:** every file pip downloads. On 2026-12-22 that was 37 of the 306 packages; the base image already has the other 269 at the locked version, and pip keeps those without checking a hash.
- **The one package built from source:** `google-apitools`, with the setuptools of the image. In an isolated build, the pip default, the newest setuptools would come from PyPI without a hash check.
- **Architectures:** the lock serves amd64 and arm64. It lists the hashes of every file of each version, and compiling for `aarch64-manylinux_2_28` gives the same file. Only the amd64 image was built.
