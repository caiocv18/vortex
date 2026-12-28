"""Online Retail II into the local DuckDB warehouse.

Downloads the UCI zip (dataset 502, CC BY 4.0) once, checks its SHA-256, extracts the workbook to
data/raw (outside git) and emits the Asset ``retail_raw``; then runs ``dbt build`` on
data/dbt/vortex_dw (bronze, prata and ouro), from the dbt venv baked into the image, so dbt and Airflow
never share dependencies. The Soda Core contract data/soda/checks.yml checks the gold table right after,
from a venv of its own too, and ``dbt docs generate --static`` keeps the docs page in data/artifacts;
only then the Asset ``retail_ouro`` is emitted.

DuckDB takes one writer per file and refuses a reader while a writer holds the file, so every task
that opens the warehouse runs in the pool ``duckdb_writer`` (1 slot, created by airflow-init).
"""

from __future__ import annotations

import hashlib
import os
import tempfile
import urllib.request
import zipfile
from datetime import datetime
from pathlib import Path

from airflow.providers.standard.operators.bash import BashOperator
from airflow.sdk import Asset, dag, task

DATA_DIR = Path(os.environ.get("VORTEX_DATA_DIR", "/opt/airflow/data"))
RAW_DIR = DATA_DIR / "raw"
DBT_PROJECT_DIR = DATA_DIR / "dbt" / "vortex_dw"
WAREHOUSE_PATH = DATA_DIR / "warehouse" / "vortex_dw.duckdb"
SODA_DIR = DATA_DIR / "soda"
DOCS_DIR = DATA_DIR / "artifacts" / "dbt-docs"
DBT_BIN = os.environ.get("VORTEX_DBT_BIN", "/opt/dbt-venv/bin/dbt")
SODA_BIN = os.environ.get("VORTEX_SODA_BIN", "/opt/soda-venv/bin/soda")

ZIP_URL = "https://archive.ics.uci.edu/static/public/502/online+retail+ii.zip"
# Measured on 2026-12-07; a different file means the source changed, and the row counts with it
ZIP_SHA256 = "572e36277c2390fbfde10664750731e0a86f55e33470d91919085f0408e67bfb"
XLSX_NAME = "online_retail_II.xlsx"

DUCKDB_POOL = "duckdb_writer"

retail_raw = Asset(name="retail_raw", uri=f"file://{RAW_DIR / XLSX_NAME}")
retail_ouro = Asset(name="retail_ouro", uri=f"file://{WAREHOUSE_PATH}")

DBT_ENV = {
    "DBT_PROFILES_DIR": str(DBT_PROJECT_DIR),
    "RETAIL_XLSX": str(RAW_DIR / XLSX_NAME),
    "VORTEX_DW_PATH": str(WAREHOUSE_PATH),
    "DBT_SEND_ANONYMOUS_USAGE_STATS": "false",
}

SODA_ENV = {
    "VORTEX_DW_PATH": str(WAREHOUSE_PATH),
    "SODA_CORE_TELEMETRY_ENABLED": "false",
}


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as file:
        for block in iter(lambda: file.read(1 << 20), b""):
            digest.update(block)
    return digest.hexdigest()


def fetch_workbook(url: str, expected_sha256: str, raw_dir: Path) -> Path:
    """Downloads the zip into raw_dir, refuses it on a checksum mismatch and extracts only the workbook.

    Skips the download when the zip already there has the expected checksum. Only the member named
    XLSX_NAME is read, so a path inside the archive never decides where a file lands.
    """
    raw_dir.mkdir(parents=True, exist_ok=True)
    zip_path = raw_dir / "online_retail_ii.zip"
    xlsx_path = raw_dir / XLSX_NAME

    if not (zip_path.exists() and sha256_of(zip_path) == expected_sha256):
        with tempfile.NamedTemporaryFile(dir=raw_dir, suffix=".part", delete=False) as part:
            part_path = Path(part.name)
        try:
            with urllib.request.urlopen(url, timeout=120) as response, part_path.open("wb") as out:  # noqa: S310
                for block in iter(lambda: response.read(1 << 20), b""):
                    out.write(block)
            actual = sha256_of(part_path)
            if actual != expected_sha256:
                raise ValueError(f"{url} has SHA-256 {actual}, expected {expected_sha256}")
            part_path.replace(zip_path)
        finally:
            part_path.unlink(missing_ok=True)

    with zipfile.ZipFile(zip_path) as archive, archive.open(XLSX_NAME) as member:
        part_path = xlsx_path.with_suffix(".part")
        with part_path.open("wb") as out:
            for block in iter(lambda: member.read(1 << 20), b""):
                out.write(block)
        part_path.replace(xlsx_path)
    return xlsx_path


@dag(
    dag_id="retail_ingest",
    schedule=None,
    start_date=datetime(2026, 12, 1),
    catchup=False,
    max_active_runs=1,
    default_args={"owner": "vortex", "retries": 0},
    tags=["vortex", "dbt", "online-retail"],
    doc_md=__doc__,
)
def retail_ingest():
    @task(outlets=[retail_raw], retries=2)
    def download_retail_zip() -> str:
        return str(fetch_workbook(ZIP_URL, ZIP_SHA256, RAW_DIR))

    dbt_build = BashOperator(
        task_id="dbt_build",
        bash_command=f"cd {DBT_PROJECT_DIR} && {DBT_BIN} build --no-use-colors",
        env=DBT_ENV,
        append_env=True,
        pool=DUCKDB_POOL,
        inlets=[retail_raw],
    )

    soda_scan = BashOperator(
        task_id="soda_scan",
        bash_command=(
            f"cd {SODA_DIR} && {SODA_BIN} contract verify --data-source datasource.yml --contract checks.yml"
        ),
        env=SODA_ENV,
        append_env=True,
        pool=DUCKDB_POOL,
    )

    # The static page embeds the manifest and the catalog, so it opens from the file with no server
    dbt_docs = BashOperator(
        task_id="dbt_docs",
        bash_command=(
            f"cd {DBT_PROJECT_DIR} && {DBT_BIN} docs generate --static --no-use-colors"
            f" && mkdir -p {DOCS_DIR} && cp target/static_index.html {DOCS_DIR}/index.html"
        ),
        env=DBT_ENV,
        append_env=True,
        pool=DUCKDB_POOL,
        outlets=[retail_ouro],
    )

    download_retail_zip() >> dbt_build >> soda_scan >> dbt_docs


retail_ingest()
