"""The Vortex events pipeline (data/pipeline) on the DirectRunner, over its test fixtures, with local output.

``rodar_pipeline`` runs ``python -m vortex_pipeline`` in Airflow's own Python, which has the Beam that
data/pipeline pins, and writes one NDJSON file per table, plus the quarantine, to
data/artifacts/vortex-events/<run>. ``conferir_saida`` fails unless those files hold what the fixtures give.

Nothing here reaches Google Cloud: no credential is mounted, and the HMAC key is a throwaway one, because the
fixtures are synthetic. data/airflow/README.md says what the load into BigQuery still needs.

Never rename this file to vortex_pipeline.py: dags/ is on sys.path in every Airflow process, so it would
shadow the package.
"""

from __future__ import annotations

import json
import os
from collections import Counter
from datetime import datetime
from pathlib import Path

from airflow.providers.standard.operators.bash import BashOperator
from airflow.sdk import dag, task

DATA_DIR = Path(os.environ.get("VORTEX_DATA_DIR", "/opt/airflow/data"))
PIPELINE_SRC = DATA_DIR / "pipeline" / "src"
FIXTURES_DIR = DATA_DIR / "pipeline" / "tests" / "fixtures"
OUTPUT_DIR = Path(os.environ.get("VORTEX_EVENTS_DIR", DATA_DIR / "artifacts" / "vortex-events"))

# From the run id, never from the logical date: a run triggered through the API has none
RUN_NAME = "{{ run_id | replace(':', '-') | replace('+', '-') }}"

# What the fixtures give, the same numbers and reasons as in data/pipeline/tests/test_pipeline.py
EXPECTED_ROWS = {
    "raw_movements": 8,
    "curated_movements": 8,
    "raw_user_events": 10,
    "curated_user_events": 10,
}
EXPECTED_REJECTED = (
    ("movements", "eventType is not MOVIMENTO_ESTOQUE"),
    ("movements", "not JSON (Expecting property name enclosed in double quotes)"),
    ("movements", "timestamp is missing"),
    ("movements", "tipoMovimentacao must be ENTRADA or SAIDA"),
    ("user_events", "eventId is missing"),
    ("user_events", "eventType is not a known authorization event"),
    ("user_events", "not a JSON object"),
)

# The key is born in the shell of the task, so neither the rendered fields nor the log ever show it. The last
# line of the output goes to conferir_saida through XCom
COMMAND = (
    "VORTEX_HMAC_KEY=\"$(python -c 'import secrets; print(secrets.token_hex(32))')\""
    " python -m vortex_pipeline --runner=DirectRunner"
    ' --movements_input="$EVENTS_FIXTURES/movements.ndjson"'
    ' --user_events_input="$EVENTS_FIXTURES/user_events.ndjson"'
    ' --output_dir="$EVENTS_OUTPUT"'
    " --source_timezone=America/Sao_Paulo"
    ' --run_id="${EVENTS_OUTPUT##*/}"'
    ' && echo "$EVENTS_OUTPUT"'
)


def read_lines(path: Path) -> list[str] | None:
    return path.read_text(encoding="utf-8").splitlines() if path.is_file() else None


def check_output(folder: Path) -> dict[str, int]:
    """The rows of each table; a ValueError lists everything that is not what the fixtures give.

    It names files and reasons, never a line: the quarantine holds the original ones, personal data included.
    """
    problems = []
    rows = {}
    for table, expected in EXPECTED_ROWS.items():
        lines = read_lines(folder / f"{table}.ndjson")
        if lines is None:
            problems.append(f"{table}.ndjson is missing")
            continue
        rows[table] = len(lines)
        if len(lines) != expected:
            problems.append(f"{table}.ndjson has {len(lines)} rows, expected {expected}")

    lines = read_lines(folder / "quarantine" / "rejected.ndjson")
    if lines is None:
        problems.append("quarantine/rejected.ndjson is missing")
    else:
        expected = Counter(EXPECTED_REJECTED)
        actual = Counter((row["kind"], row["error"]) for row in map(json.loads, lines))
        problems += [f"quarantine lacks {kind}: {error}" for kind, error in (expected - actual).elements()]
        problems += [f"quarantine also has {kind}: {error}" for kind, error in (actual - expected).elements()]

    if problems:
        raise ValueError(f"{folder}: " + "; ".join(problems))
    return rows


@dag(
    dag_id="vortex_events",
    schedule=None,
    start_date=datetime(2026, 12, 1),
    catchup=False,
    max_active_runs=1,
    default_args={"owner": "vortex", "retries": 0},
    tags=["vortex", "beam"],
    doc_md=__doc__,
)
def vortex_events():
    rodar_pipeline = BashOperator(
        task_id="rodar_pipeline",
        bash_command=COMMAND,
        # Not the whole environment of the scheduler, with the JWT secret and the login of retail_carga: Beam
        # hands its own to Prism, a binary it downloads without checking a hash
        env={
            "PATH": os.environ["PATH"],
            # Beam keeps Prism in ~/.apache_beam
            "HOME": os.environ["HOME"],
            "PYTHONPATH": str(PIPELINE_SRC),
            # The mount is read-only
            "PYTHONDONTWRITEBYTECODE": "1",
            "VORTEX_HMAC_KEY_VERSION": "throwaway",
            "EVENTS_FIXTURES": str(FIXTURES_DIR),
            "EVENTS_OUTPUT": f"{OUTPUT_DIR}/{RUN_NAME}",
        },
        append_env=False,
    )

    @task
    def conferir_saida(folder: str) -> dict[str, int]:
        return check_output(Path(folder))

    conferir_saida(rodar_pipeline.output)


vortex_events()
