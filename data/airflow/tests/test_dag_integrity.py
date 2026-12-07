"""Integrity of every DAG in dags/: imports cleanly, and retail_ingest keeps its shape.

Reads DagBag.dags directly: get_dag goes to the metadata database, which the tests do without.

Runs inside the Airflow image (README.md, "Tests"); the DAG CI comes in phase 2.
"""

import hashlib
import zipfile

import pytest

WAREHOUSE_WRITERS = {"dbt_build"}


def test_no_import_errors(dag_bag):
    assert dag_bag.import_errors == {}


def test_every_dag_has_tags_and_no_catchup(dag_bag):
    assert dag_bag.dags, "no DAG was loaded"
    for dag_id, dag in dag_bag.dags.items():
        assert dag.tags, f"{dag_id} has no tags"
        assert dag.catchup is False, f"{dag_id} would backfill"


def test_retail_ingest_order(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    assert dag is not None
    assert dag.get_task("download_retail_zip").downstream_task_ids == {"dbt_build"}


def test_retail_ingest_emits_retail_raw(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    outlets = dag.get_task("download_retail_zip").outlets
    assert [asset.name for asset in outlets] == ["retail_raw"]


def test_warehouse_writers_share_the_single_slot_pool(dag_bag):
    dag = dag_bag.dags.get("retail_ingest")
    for task_id in WAREHOUSE_WRITERS:
        assert dag.get_task(task_id).pool == "duckdb_writer", task_id


def test_dbt_runs_from_its_own_venv(dag_bag):
    task = dag_bag.dags.get("retail_ingest").get_task("dbt_build")
    assert task.bash_command.split("&&")[1].split()[0] == "/opt/dbt-venv/bin/dbt"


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
    with pytest.raises(ValueError, match="SHA-256"):
        retail_ingest.fetch_workbook(source.as_uri(), "0" * 64, raw)
    assert list(raw.iterdir()) == []
