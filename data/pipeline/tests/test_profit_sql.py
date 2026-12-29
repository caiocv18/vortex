"""The SQL over curated_movements computes the profit instead of reading the column.

The application published a wrong profit for sales of two or more units, and the rows already loaded keep it
(ADR 0008, amendment of 2026-12-28 on the profit). BigQuery is out of reach here, so this checks the text.
"""

import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[3]
VIEWS = ROOT / "infra/terraform/gcp/data/bigquery.tf"
VERIFY = ROOT / "data/scripts/dataproc.sh"

COMPUTED = "(sale_value - supplier_value) * quantity"
# The column itself; as an alias the name is fine
RAW_PROFIT = re.compile(r"(?<!\bAS )\bprofit\b")


def test_no_view_reads_the_raw_profit():
    queries = re.findall(r"<<-SQL\n(.*?)\n +SQL\n", VIEWS.read_text(encoding="utf-8"), re.DOTALL)
    # v_daily_sales sums the profit of v_movements: only a view over the base table can see the raw column
    over_the_table = [query for query in queries if "${local.curated_movements}" in query]

    assert len(over_the_table) == 1
    assert RAW_PROFIT.findall(over_the_table[0]) == []
    assert f"{COMPUTED} AS profit" in over_the_table[0]


def test_the_batch_check_does_not_read_the_raw_profit():
    script = VERIFY.read_text(encoding="utf-8")
    (query,) = re.findall(r"WITH spark AS .*? AS only_bigquery", script, re.DOTALL)

    assert RAW_PROFIT.findall(query) == []
    assert f"SUM({COMPUTED}) AS profit" in query
