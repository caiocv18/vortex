"""Integrity of every DAG in dags/: imports cleanly, declares its owner and its retries, and retail_ingest and
retail_carga keep their shape.

Reads DagBag.dags directly: get_dag goes to the metadata database, which only the tests that run a DAG need.

Runs in the job data-airflow of data.yml and inside the Airflow image (README.md, "Tests").
"""

import hashlib
import os
import subprocess
import zipfile
from itertools import pairwise

import pytest

# Every task that opens the DuckDB file: a reader fails while a writer holds it
WAREHOUSE_TASKS = {"dbt_build", "soda_scan", "dbt_docs"}


def test_no_import_errors(dag_bag):
    assert dag_bag.import_errors == {}


def test_every_dag_has_tags_and_no_catchup(dag_bag):
    assert dag_bag.dags, "no DAG was loaded"
    for dag_id, dag in dag_bag.dags.items():
        assert dag.tags, f"{dag_id} has no tags"
        assert dag.catchup is False, f"{dag_id} would backfill"


def test_every_dag_declares_its_owner_and_its_retries(dag_bag):
    for dag_id, dag in dag_bag.dags.items():
        assert dag.default_args.get("owner", "airflow") != "airflow", f"{dag_id} has no owner of its own"
        assert "retries" in dag.default_args, f"{dag_id} leaves its retries to the Airflow configuration"


def test_retail_ingest_order(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    assert dag is not None
    chain = ["download_retail_zip", "dbt_build", "soda_scan", "dbt_docs"]
    for upstream, downstream in pairwise(chain):
        assert dag.get_task(upstream).downstream_task_ids == {downstream}
    assert dag.get_task("dbt_docs").downstream_task_ids == set()


def test_retail_ingest_emits_retail_raw(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    outlets = dag.get_task("download_retail_zip").outlets
    assert [asset.name for asset in outlets] == ["retail_raw"]


def test_retail_ouro_comes_only_after_the_soda_contract(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    emitters = [task.task_id for task in dag.tasks if any(a.name == "retail_ouro" for a in task.outlets)]
    assert emitters == ["dbt_docs"]
    assert "soda_scan" in dag.get_task("dbt_docs").upstream_task_ids


def test_warehouse_tasks_share_the_single_slot_pool(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    for task_id in WAREHOUSE_TASKS:
        assert dag.get_task(task_id).pool == "duckdb_writer", task_id


@pytest.mark.parametrize(
    ("task_id", "binary"),
    [
        ("dbt_build", "/opt/dbt-venv/bin/dbt"),
        ("dbt_docs", "/opt/dbt-venv/bin/dbt"),
        ("soda_scan", "/opt/soda-venv/bin/soda"),
    ],
)
def test_tools_run_from_their_own_venvs(dag_bag, task_id, binary):
    task = dag_bag.dags.get("retail_ingest").get_task(task_id)
    assert task.bash_command.split("&&")[1].split()[0] == binary


def test_docs_are_static_and_kept_as_an_artifact(dag_bag):
    command = dag_bag.dags.get("retail_ingest").get_task("dbt_docs").bash_command
    assert "docs generate --static" in command
    assert command.endswith("/opt/airflow/data/artifacts/dbt-docs/index.html")


def _zip_with_workbook(tmp_path, content=b"workbook bytes"):
    import retail_ingest

    source = tmp_path / "source.zip"
    with zipfile.ZipFile(source, "w") as archive:
        archive.writestr(retail_ingest.XLSX_NAME, content)
        archive.writestr("../outside.txt", b"never extracted")
    return source, hashlib.sha256(source.read_bytes()).hexdigest()


def test_fetch_workbook_extracts_only_the_workbook(tmp_path):
    import retail_ingest

    source, digest = _zip_with_workbook(tmp_path)
    raw = tmp_path / "raw"
    xlsx = retail_ingest.fetch_workbook(source.as_uri(), digest, raw)
    assert xlsx.read_bytes() == b"workbook bytes"
    assert sorted(p.name for p in raw.iterdir()) == ["online_retail_II.xlsx", "online_retail_ii.zip"]
    assert not (tmp_path / "outside.txt").exists()


def test_fetch_workbook_skips_a_zip_it_already_has(tmp_path):
    import retail_ingest

    source, digest = _zip_with_workbook(tmp_path)
    raw = tmp_path / "raw"
    retail_ingest.fetch_workbook(source.as_uri(), digest, raw)
    source.unlink()  # a second download would fail now
    assert retail_ingest.fetch_workbook(source.as_uri(), digest, raw).exists()


def test_fetch_workbook_refuses_a_wrong_checksum(tmp_path):
    import retail_ingest

    source, _ = _zip_with_workbook(tmp_path)
    raw = tmp_path / "raw"
    url, wrong_digest = source.as_uri(), "0" * 64
    with pytest.raises(ValueError, match="SHA-256"):
        retail_ingest.fetch_workbook(url, wrong_digest, raw)
    assert list(raw.iterdir()) == []


def test_retail_carga_loads_and_then_checks_the_events(dag_bag):
    dag = dag_bag.dags.get("retail_carga")
    assert {task.task_id for task in dag.tasks} == {"carregar", "conferir_eventos"}
    assert dag.get_task("carregar").downstream_task_ids == {"conferir_eventos"}
    assert dag.max_active_runs == 1


def test_retail_carga_never_retries_on_its_own(dag_bag):
    # A retry of a failed login counts towards the five that block the user
    assert {task.retries for task in dag_bag.dags.get("retail_carga").tasks} == {0}


def test_only_the_load_takes_the_warehouse_slot(dag_bag):
    dag = dag_bag.dags.get("retail_carga")
    assert dag.get_task("carregar").pool == "duckdb_writer"
    assert dag.get_task("conferir_eventos").pool == "default_pool"


def test_retail_carga_keeps_params_and_secrets_out_of_the_command(dag_bag):
    for task in dag_bag.dags.get("retail_carga").tasks:
        assert "{{" not in task.bash_command
        assert not [name for name in task.env if "PASSWORD" in name or "USER" in name]


@pytest.mark.parametrize(("task_id", "module"), [("carregar", "carga"), ("conferir_eventos", "eventos")])
def test_the_interpreter_of_each_task_imports_its_module(dag_bag, task_id, module):
    # duckdb and confluent-kafka live in different Pythons of the image, and data/common is a mount
    task = dag_bag.dags.get("retail_carga").get_task(task_id)
    python = task.bash_command.split()[0]
    subprocess.run(  # noqa: S603
        [python, "-c", f"import vortex_common.{module}"], env={**os.environ, **task.env}, check=True
    )
