import os
import subprocess
import sys
import tempfile
from pathlib import Path

import pytest

DAGS_DIR = Path(__file__).resolve().parent.parent / "dags"

# The scheduler puts dags/ on sys.path; the tests do the same to import the DAG modules
sys.path.insert(0, str(DAGS_DIR))

# Airflow reads its settings on the first import, so they are in place before any test runs. With a throwaway
# home and SQLite, a run inside the image never writes to the Postgres, the logs or the artifacts of the local
# stack
_home = tempfile.TemporaryDirectory(prefix="airflow-tests-", ignore_cleanup_errors=True)
os.environ.update(
    AIRFLOW_HOME=_home.name,
    AIRFLOW__DATABASE__SQL_ALCHEMY_CONN=f"sqlite:///{_home.name}/airflow.db",
    # A pooled aiosqlite connection outlives its event loop, and closing it at exit prints a traceback
    AIRFLOW__DATABASE__SQL_ALCHEMY_POOL_ENABLED="false",
    AIRFLOW__CORE__DAGS_FOLDER=str(DAGS_DIR),
    AIRFLOW__CORE__LOAD_EXAMPLES="false",
    VORTEX_EVENTS_DIR=f"{_home.name}/vortex-events",
)
# Airflow records who runs each command and each task, and fails without a name. The command of the README
# runs with the UID of the host, which has no name in the image
os.environ.setdefault("USER", "airflow")


@pytest.fixture(scope="session")
def dag_bag():
    from airflow.dag_processing.dagbag import DagBag

    # known_pools turns a task in a pool that airflow-init does not create into an import error
    return DagBag(dag_folder=str(DAGS_DIR), known_pools={"default_pool", "duckdb_writer"})


@pytest.fixture(scope="session")
def metadata_db():
    """The schema dag.test() writes the run to; the integrity tests never open the database."""
    subprocess.run([sys.executable, "-m", "airflow", "db", "migrate"], check=True)
