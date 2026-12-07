import sys
from pathlib import Path

import pytest

DAGS_DIR = Path(__file__).resolve().parent.parent / "dags"

# The scheduler puts dags/ on sys.path; the tests do the same to import the DAG modules
sys.path.insert(0, str(DAGS_DIR))


@pytest.fixture(scope="session")
def dag_bag():
    from airflow.dag_processing.dagbag import DagBag

    # known_pools turns a task in a pool that airflow-init does not create into an import error
    return DagBag(dag_folder=str(DAGS_DIR), known_pools={"default_pool", "duckdb_writer"})
