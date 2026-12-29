"""The DAG vortex_events: its shape, two real runs on the DirectRunner and what makes conferir_saida fail.

The runs use the Beam of the image's lock, which no other test exercises. Beam hands the pipeline to Prism, a
Go runner that it downloads to the home folder once. The command that README.md gives for the image runs with
no writable home, so there Beam falls back to its Python runner; CI and the stack use Prism.
"""

import json
import re
import subprocess
from pathlib import Path

import pytest

DAG_ID = "vortex_events"
TABLES = ("raw_movements", "curated_movements", "raw_user_events", "curated_user_events")


def read_ndjson(path: Path) -> list[dict]:
    return [json.loads(line) for line in path.read_text(encoding="utf-8").splitlines()]


def write_ndjson(path: Path, rows: list[dict]) -> None:
    path.write_text("".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")


def user_keys(folder: Path) -> set[str]:
    rows = read_ndjson(folder / "curated_movements.ndjson")
    return {row["user_key"] for row in rows if row["user_key"]}


@pytest.fixture(scope="module")
def dag(dag_bag):
    dag = dag_bag.dags.get(DAG_ID)
    assert dag is not None, dag_bag.import_errors
    return dag


@pytest.fixture(scope="module")
def dag_run(dag, metadata_db):
    return dag.test()


@pytest.fixture(scope="module")
def output(dag_run) -> Path:
    import vortex_events

    return vortex_events.OUTPUT_DIR / dag_run.run_id.replace(":", "-").replace("+", "-")


def test_the_check_comes_after_the_pipeline_and_nothing_retries(dag):
    assert {task.task_id for task in dag.tasks} == {"rodar_pipeline", "conferir_saida"}
    assert dag.get_task("rodar_pipeline").downstream_task_ids == {"conferir_saida"}
    assert {task.retries for task in dag.tasks} == {0}
    assert dag.max_active_runs == 1
    assert dag.schedule is None


def test_the_command_holds_no_template_and_the_environment_no_key(dag):
    # The UI shows both; the key only exists inside the shell of the task
    task = dag.get_task("rodar_pipeline")
    assert "{{" not in task.bash_command
    assert "VORTEX_HMAC_KEY" not in task.env


def test_the_command_does_not_inherit_the_secrets_of_the_scheduler(dag, monkeypatch):
    # Beam runs Prism, a binary downloaded without a hash check, with the environment of the command
    secrets = {"RETAIL_LOADER_PASSWORD", "AIRFLOW__API_AUTH__JWT_SECRET"}
    for name in secrets:
        monkeypatch.setenv(name, "x")
    # Names only: a failure prints what it compares
    inherited = secrets.intersection(dag.get_task("rodar_pipeline").get_env({}))
    assert inherited == set()


def test_a_run_writes_every_table_and_the_quarantine(dag_run, output):
    assert dag_run.state == "success"
    states = {ti.task_id: ti.state for ti in dag_run.get_task_instances()}
    assert states == {"rodar_pipeline": "success", "conferir_saida": "success"}
    counts = {table: len(read_ndjson(output / f"{table}.ndjson")) for table in TABLES}
    assert counts == {
        "raw_movements": 8,
        "curated_movements": 8,
        "raw_user_events": 10,
        "curated_user_events": 10,
    }
    assert len(read_ndjson(output / "quarantine" / "rejected.ndjson")) == 7


def test_the_folder_is_named_after_the_run(dag_run, output):
    # The colons of the run id break a Windows path, and Docker reads them as a separator in a mount
    assert re.search(r"[:+]", dag_run.run_id)
    assert re.fullmatch(r"[A-Za-z0-9_.-]+", output.name)
    assert {row["run_id"] for row in read_ndjson(output / "raw_movements.ndjson")} == {output.name}


def test_a_fixture_line_less_fails_the_check(dag, output, tmp_path):
    import vortex_events

    fixtures = tmp_path / "fixtures"
    fixtures.mkdir()
    for source in vortex_events.FIXTURES_DIR.glob("*.ndjson"):
        lines = source.read_text(encoding="utf-8").splitlines(keepends=True)
        kept = [line for line in lines if "AJUSTE" not in line]
        assert len(lines) - len(kept) == (1 if source.name == "movements.ndjson" else 0)
        (fixtures / source.name).write_text("".join(kept), encoding="utf-8")
    task = dag.get_task("rodar_pipeline")
    shorter = tmp_path / "shorter"
    env = {**task.get_env({}), "EVENTS_FIXTURES": str(fixtures), "EVENTS_OUTPUT": str(shorter)}

    result = subprocess.run(  # noqa: S603
        ["/bin/bash", "-c", task.bash_command], env=env, check=True, capture_output=True, text=True
    )

    with pytest.raises(ValueError, match="tipoMovimentacao must be ENTRADA or SAIDA"):
        vortex_events.check_output(shorter)
    # The key is new in every run and is never printed
    assert user_keys(shorter)
    assert user_keys(shorter).isdisjoint(user_keys(output))
    assert not re.search(r"[0-9a-f]{64}", result.stdout + result.stderr)


@pytest.fixture
def written(tmp_path) -> Path:
    """The files of a good run, with only what check_output reads."""
    import vortex_events

    for table, rows in vortex_events.EXPECTED_ROWS.items():
        write_ndjson(tmp_path / f"{table}.ndjson", [{}] * rows)
    (tmp_path / "quarantine").mkdir()
    write_ndjson(
        tmp_path / "quarantine" / "rejected.ndjson",
        [{"kind": kind, "error": error, "line": "x"} for kind, error in vortex_events.EXPECTED_REJECTED],
    )
    return tmp_path


def test_the_check_returns_the_rows_of_each_table(written):
    import vortex_events

    assert vortex_events.check_output(written) == vortex_events.EXPECTED_ROWS


@pytest.mark.parametrize("name", [*(f"{table}.ndjson" for table in TABLES), "quarantine/rejected.ndjson"])
def test_a_missing_file_fails_the_check(written, name):
    import vortex_events

    (written / name).unlink()
    with pytest.raises(ValueError, match=f"{re.escape(name)} is missing"):
        vortex_events.check_output(written)


@pytest.mark.parametrize("table", TABLES)
def test_an_empty_table_fails_the_check(written, table):
    import vortex_events

    (written / f"{table}.ndjson").write_text("", encoding="utf-8")
    with pytest.raises(ValueError, match=rf"{table}\.ndjson has 0 rows"):
        vortex_events.check_output(written)


def test_a_table_with_a_row_less_fails_the_check(written):
    import vortex_events

    write_ndjson(written / "raw_movements.ndjson", [{}] * 7)
    with pytest.raises(ValueError, match=r"raw_movements\.ndjson has 7 rows, expected 8"):
        vortex_events.check_output(written)


def test_the_right_number_of_wrong_lines_in_quarantine_fails_the_check(written):
    import vortex_events

    path = written / "quarantine" / "rejected.ndjson"
    rows = read_ndjson(path)
    rows[0] = {"kind": "movements", "error": "quantidade is missing", "line": "alice"}
    write_ndjson(path, rows)
    with pytest.raises(ValueError, match="quantidade is missing") as failure:
        vortex_events.check_output(written)
    # The quarantined line carries personal data, and the message goes to the task log
    assert "alice" not in str(failure.value)
