"""Sends a slice of Online Retail II through the Vortex API and proves one Kafka event per movement.

The slice is the best-selling products of the last weeks of the gold layer, one SAIDA per product and week,
plus the returns and a synthetic replenishment that keeps the stock above the alert threshold. The code is
data/common (``vortex_common``), mounted read-only; the ledger is the schema ``carga`` of the DuckDB
warehouse, so a second run posts nothing and a run that died resumes where it stopped.

Needs the Vortex up with ``-m kafka``, the warehouse of ``retail_ingest`` and the user that
data/scripts/create-retail-loader.sh creates. The API stamps every movement with the current time: the
weeks of the slice order the load, they do not show up in the reports by period.

``carregar`` is a single task on purpose: it does everything that talks to the API, so there is one login per
run and no token ever goes through XCom. No task retries on its own: five failed logins block the user, and a
movement whose answer was lost is looked up by the next run, not sent again.
"""

from __future__ import annotations

import os
from datetime import datetime
from pathlib import Path

from airflow.providers.standard.operators.bash import BashOperator
from airflow.sdk import Asset, Param, dag

DATA_DIR = Path(os.environ.get("VORTEX_DATA_DIR", "/opt/airflow/data"))
COMMON_SRC = DATA_DIR / "common" / "src"
WAREHOUSE_PATH = DATA_DIR / "warehouse" / "vortex_dw.duckdb"
EXPORT_PATH = DATA_DIR / "artifacts" / "retail-carga" / "movimentos.json"
# duckdb lives in the dbt venv only, and confluent-kafka in Airflow's own Python only
DBT_PYTHON = os.environ.get("VORTEX_DBT_PYTHON", "/opt/dbt-venv/bin/python")
KAFKA_BOOTSTRAP = "kafka:19092"

DUCKDB_POOL = "duckdb_writer"

retail_ouro = Asset(name="retail_ouro", uri=f"file://{WAREHOUSE_PATH}")

COMMON_ENV = {
    "PYTHONPATH": str(COMMON_SRC),
    # The mount is read-only
    "PYTHONDONTWRITEBYTECODE": "1",
    "RETAIL_EXPORT_PATH": str(EXPORT_PATH),
}


@dag(
    dag_id="retail_carga",
    schedule=None,
    start_date=datetime(2026, 12, 1),
    catchup=False,
    max_active_runs=1,
    default_args={"owner": "vortex", "retries": 0},
    tags=["vortex", "kafka", "online-retail"],
    doc_md=__doc__,
    params={
        "vortex_base_url": Param(
            "http://host.docker.internal:8080", type="string", format="uri", description="Main application"
        ),
        "vortex_auth_url": Param(
            "http://host.docker.internal:8081",
            type="string",
            format="uri",
            description="Authorization service",
        ),
        "n_produtos": Param(200, type="integer", minimum=1, maximum=500, description="Best-selling products"),
        "n_semanas": Param(8, type="integer", minimum=1, maximum=26, description="Last weeks of the dataset"),
    },
)
def retail_carga():
    # The params go through the environment, never into the command line. The password is not here: the
    # scheduler's own environment carries it (docker-compose.yaml), so no rendered field shows it
    carregar = BashOperator(
        task_id="carregar",
        bash_command=f"{DBT_PYTHON} -m vortex_common.carga",
        env={
            **COMMON_ENV,
            "VORTEX_DW_PATH": str(WAREHOUSE_PATH),
            "VORTEX_BASE_URL": "{{ params.vortex_base_url }}",
            "VORTEX_AUTH_URL": "{{ params.vortex_auth_url }}",
            "RETAIL_N_PRODUTOS": "{{ params.n_produtos }}",
            "RETAIL_N_SEMANAS": "{{ params.n_semanas }}",
        },
        append_env=True,
        pool=DUCKDB_POOL,
        inlets=[retail_ouro],
    )

    conferir_eventos = BashOperator(
        task_id="conferir_eventos",
        bash_command="python -m vortex_common.eventos",
        env={**COMMON_ENV, "KAFKA_BOOTSTRAP_SERVERS": KAFKA_BOOTSTRAP},
        append_env=True,
    )

    carregar >> conferir_eventos


retail_carga()
