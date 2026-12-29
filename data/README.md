# Data pipeline

An Apache Beam pipeline that turns Vortex events into BigQuery tables on Google Cloud, with personal data pseudonymized before any analyst can see it. The decision and its alternatives are in [ADR 0008](../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md); the infrastructure is the `gcp/data` stack in [infra/terraform](../infra/terraform/README.md#google-cloud-data).

```mermaid
flowchart LR
    events[[NDJSON events<br/>movements, accounts]] --> parse[Parse and validate]
    parse -->|invalid| quarantine[(quarantine/<br/>local or landing bucket)]
    parse --> raw[(vortex_raw<br/>personal data, 30 days)]
    parse --> curate[Pseudonymize<br/>HMAC-SHA256, IP networks]
    curate --> curated[(vortex_curated)]
    curated -->|authorized dataset| views[vortex_analytics<br/>views only]
    views --> analyst([analyst-reader])
    subgraph ingest [Ingestion project]
        raw
        curated
    end
    subgraph analytics [Analytics project]
        views
    end
```

## Layout

| Path | What it holds |
|---|---|
| `pipeline/src/vortex_pipeline/parse.py` | One parser per event type: required fields, strict types, UTC timestamps, token ids dropped |
| `pipeline/src/vortex_pipeline/curate.py` | Column and attribute allowlists of the curated tables |
| `pipeline/src/vortex_pipeline/pseudonymize.py` | HMAC pseudonyms and IP networks |
| `pipeline/src/vortex_pipeline/keys.py` | The HMAC key, read from the environment or Secret Manager and never printed |
| `pipeline/src/vortex_pipeline/pipeline.py` | The Beam graph: read, parse, curate, write one NDJSON file per table or, with `--bigquery_project`, append to BigQuery |
| `pipeline/src/vortex_pipeline/dataflow_check.py` | Compares a job with a local run and hashes the analytics views |
| `pipeline/src/vortex_pipeline/bigquery_sandbox.py` | Appends the files to BigQuery and proves who can read what |
| `pipeline/src/vortex_pipeline/rebase.py` | Shifts a sample's date-times by one delta, so its newest event lands now |
| `policy_tags.json` | The raw columns that carry the policy tag, read by Terraform and by `sandbox.sh prove` |
| `pipeline/tests/` | Unit tests and an end-to-end run on the DirectRunner over `tests/fixtures/` |
| `kill-switch/` | The Cloud Run function that unlinks billing from the ingestion project when the budget reports too much spend; its own uv project, deployed by `infra/terraform/gcp/data` (`requirements.txt` is exported from `uv.lock`: `uv export --no-dev --locked --no-header --no-emit-project -o requirements.txt`) |
| `spark/` | The Spark batch: `src/vortex_spark/aggregate.py` (movements per day, product and type, Spark SQL expressions only), `job.py` (BigQuery in and out through the connector) and `main.py`, the batch's main file; its own uv project on Python 3.13 |
| `common/` | `vortex_common`, the Vortex API client and the idempotent Online Retail II load that the DAG `retail_carga` runs inside the Airflow image; its own uv project |
| `schemas/` | The five table schemas (four of the pipeline, one of the Spark batch), read by the tests and by Terraform |
| `airflow/` | Local Airflow 3.4 (LocalExecutor) and its DAGs, among them `retail_ingest`, which loads Online Retail II into the DuckDB warehouse, `retail_carga`, which sends a slice of it through the Vortex API, and `vortex_events`, which runs this pipeline on the DirectRunner over `pipeline/tests/fixtures/`; DAG integrity tests in `airflow/tests/`; `requirements.txt` holds the hash-locked packages of the Airflow image |
| `dbt/vortex_dw/` | The dbt-duckdb project of that warehouse (bronze, prata and ouro of Online Retail II, CC BY 4.0), run by `retail_ingest`; `dbt/requirements.txt` is the hash-locked venv of the Airflow image |
| `soda/` | The Soda Core 4 contract (`checks.yml`) on the gold table, run by `retail_ingest` after `dbt build`; `requirements.txt` is its hash-locked venv |
| `scripts/` | Key generation, the lock of the Airflow image (`lock-airflow.sh`), the user of `retail_carga`, the API sample and the Kafka capture, the local run, the sandbox load and proof and the Dataflow job and the Dataproc batch |

## Tables

| Table | Dataset | Personal data |
|---|---|---|
| `raw_movements` | `vortex_raw` | the user in `user_id`, the session, the producer's free text |
| `raw_user_events` | `vortex_raw` | username, e-mail, IP address, user agent, session |
| `curated_movements` | `vortex_curated` | none in clear: `user_key` |
| `curated_user_events` | `vortex_curated` | none in clear: `user_key`, `email_key`, `ip_prefix` |

A pseudonym is the HMAC-SHA256 of the trimmed, lowercased value, so `Bob` and `bob ` are the same person and the same `user_key` joins movements with logins. It is still personal data under the LGPD: the key links it back. Every curated row records `hmac_key_version`.

The views of `vortex_analytics` keep the newest copy of each `event_id`, because loads append and a rerun appends the same events again.

## Running it

Requirements: Python 3.12 and [uv](https://docs.astral.sh/uv/) 0.13. From the repository root:

```bash
cd data/pipeline
uv sync --locked
uv run ruff check . && uv run ruff format --check .
uv run pytest
```

The tests need no key and no cloud account, and the floor is 100% of lines and branches. On the first run, the DirectRunner of Beam 2.78 downloads Prism, the Go runner it hands the pipeline to, from the Apache Beam GitHub releases into `~/.apache_beam/cache/prism` (a 26 MB zip, 67 MB unpacked).

To run the pipeline on the fixtures, create a key once and run it:

```bash
data/scripts/generate-hmac-key.sh    # writes data/.env (mode 600); refuses to replace an existing key
data/scripts/run-local.sh            # writes data/out/<run id>/*.ndjson and quarantine/rejected.ndjson
```

`run-local.sh MOVEMENTS_GLOB USER_EVENTS_GLOB` reads other files; with `--rebase-to-today` first (files, not globs), it shifts every date-time of both by one delta so the newest event lands now, keeping the intervals between events. The inventory API's date-times carry no offset, so they are read in `SOURCE_TIMEZONE` (default `America/Sao_Paulo`). `data/out/` and `data/.env` are git-ignored: the raw files and the quarantine hold personal data.

The local Airflow runs the same pipeline over the fixtures with no key to create: DAG `vortex_events` ([airflow/README.md](airflow/README.md#vortex_events)), which writes to `data/artifacts/vortex-events/<run>/` and checks the result.

## Loading into BigQuery

After the `gcp/data` stack is applied and the operator has run `gcloud auth application-default login`:

```bash
data/scripts/sandbox.sh load     # appends the newest data/out run, as pipeline-launcher
data/scripts/sandbox.sh prove    # row counts, v_user_activity read as analyst-reader, base tables and tagged columns refused
```

Both act as a service account through impersonation (the organization forbids service account keys) and read the project ids from the stack's outputs. `prove` exits 1 if the analyst can read a base table, if `v_user_activity` comes back empty, if `pipeline-launcher` can read a column of `policy_tags.json` or is refused for another reason than the policy tag, or if the operator is refused on those columns. The tag needs billing, so in the BigQuery sandbox `prove` fails on it. Every load appends: a truncating load or `CREATE OR REPLACE` would drop the column policy tags.

The partitions expire by event date (30 days in the raw tables, 60 in the curated ones), so a loaded sample leaves the view empty once its events are older than that, and `prove` turns red. Reload it with the dates shifted:

```bash
data/scripts/run-local.sh --rebase-to-today data/landing/<date>/movements.ndjson data/landing/<date>/user_events.ndjson
data/scripts/sandbox.sh load && data/scripts/sandbox.sh prove
```

## Running on Dataflow

With the `gcp/data` stack applied with billing and the key in the secret `vortex-hmac-key` ([infra/terraform](../infra/terraform/README.md#google-cloud-data)):

```bash
export AWS_PROFILE=<profile of the Terraform state>
data/scripts/dataflow.sh upload             # the test fixtures go to the landing bucket
data/scripts/dataflow.sh run                # shows the options, asks, submits ONE PAID JOB and waits (about 5 minutes)
data/scripts/dataflow.sh verify <run id>    # rows, curated content and quarantine against a local run
data/scripts/dataflow.sh views              # rows and SHA-256 of each view, as analyst-reader
data/scripts/dataflow.sh run --prove-cutoff # limit of 120 seconds instead of 30 minutes: the job must be cancelled (exit 1)
data/scripts/dataflow.sh clean              # empties the temporary bucket; refuses while a job is active
```

The job uses the fixtures, one `n1-standard-1` worker, and runs as `dataflow-worker`, submitted by `pipeline-launcher`. If the launcher dies (Ctrl-C included), `run` cancels the job; in every case it waits for the job to end, then empties the temporary bucket, where Beam leaves the raw rows in clear. A new run appends again, so never resubmit in a loop: the views keep the newest copy of each event. The quarantine goes to `quarantine/<run id>/` in the landing bucket. The raw partitions of the fixtures expire from 2026-12-11; after that, `verify` fails on the raw counts.

## Running on Dataproc

A PySpark batch on Serverless for Apache Spark (runtime 4.0: Spark 4.2, Java 25, Python 3.13) that reads `vortex_curated.curated_movements` and appends one row per day (America/Sao_Paulo), product and movement type to `vortex_spark.daily_product_movements` ([ADR 0008](../docs/adr/0008-data-pipeline-on-google-cloud-with-pseudonymization.md), Dataproc amendment). It never selects `user_key`, so no pseudonym reaches the aggregate.

Tests run Spark in local mode, which needs Java 17, 21 or 25 (Spark 4.2 refuses the distro's default 27):

```bash
cd data/spark
uv sync --locked
JAVA_HOME=~/.sdkman/candidates/java/25.0.5-tem uv run pytest   # 100% of lines and branches
```

With the `gcp/data` stack applied with billing (the batch needs a paid account: its smallest size is 12 vCPU, above the Free Trial's 8):

```bash
export AWS_PROFILE=<profile of the Terraform state>
data/scripts/dataproc.sh submit          # shows the batch, asks, submits ONE PAID BATCH (--ttl 10m) and follows it
data/scripts/dataproc.sh verify <batch>  # the rows it appended, compared with the same aggregate in SQL
data/scripts/dataproc.sh clean           # refuses while a batch or session is active; empties the dependencies bucket
```

The batch is the smallest the service accepts (a 4-core driver and two 4-core executors, no autoscaling) on the standard tier with 1 GiB per core (8.4 DCU, inside the project's quota of 10 DCU per region; the default 31 GiB per node would count 16.5), about US$ 0.09 for 10 minutes at list price (the first successful batch, on 2026-12-04, took 1 min 41 s and about US$ 0.003); `submit` prints the usage the service measured and its estimated cost. It runs as `dataproc-worker` (`--user-workload-authentication-type=SERVICE_ACCOUNT`; from runtime 3.0 a batch would otherwise run with the submitter's credentials), submitted by `pipeline-launcher`. If the script dies, it cancels the batch; in every case it waits for a terminal state and empties the dependencies bucket. Each batch appends a full snapshot with its own `run_id`: read the newest one. The connector's `createDisposition=CREATE_NEVER` does not guard its direct write, so the job reads the target's schema first and writes nothing when the table is missing or differs.

## A real sample from Kafka

The fixtures are synthetic on purpose (they carry the lines the quarantine must reject). A real sample comes from the two topics the pipeline reads, with fictitious people only:

```bash
./start-vortex.sh --modo leve -e dev -m kafka --no-interaction  # both backends publish to Kafka (about 1 GB)
data/scripts/seed-api.sh        # 3 users <name>-<stamp>@example.com sign up, move stock in and out, sign in again
data/scripts/capture-kafka.sh   # drains vortex.movimento.estoque and vortex-user-events into data/landing/<date>/
```

`capture-kafka.sh` reads from the first offset to the end offset measured when it starts, in a throwaway `apache/kafka:4.4.0` container (the broker image has no CLI tools), and writes nothing if any e-mail outside `example.com` shows up. `data/landing/` is git-ignored: the account events carry e-mail and IP addresses in clear.
