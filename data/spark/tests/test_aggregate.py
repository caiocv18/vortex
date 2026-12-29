from datetime import date
from decimal import Decimal

import pytest
from conftest import bigquery_schema, movement, utc

from vortex_spark.aggregate import SOURCE_COLUMNS, SessionTimeZoneError, daily_movements

COMPUTED_AT = utc(2026, 12, 3, 18)


def rows_by_key(frame):
    return {
        (row["movement_date"], row["product_id"], row["movement_type"]): row.asDict()
        for row in frame.collect()
    }


def test_output_matches_the_bigquery_schema_column_by_column(curated):
    result = daily_movements(curated(movement("e1", utc(2026, 12, 1, 15))), "batch-1", COMPUTED_AT)

    assert [(f.name, f.dataType) for f in result.schema.fields] == [
        (f.name, f.dataType) for f in bigquery_schema("spark_daily_movements").fields
    ]


def test_sums_per_day_product_and_type(curated):
    frame = curated(
        movement("e1", utc(2026, 12, 1, 15), quantity=2),
        movement("e2", utc(2026, 12, 1, 16), quantity=3, profit=Decimal("1.25")),
        movement(
            "e3",
            utc(2026, 12, 1, 17),
            movement_type="ENTRADA",
            quantity=10,
            sale_value=None,
            profit=None,
        ),
        movement("e4", utc(2026, 12, 1, 18), product_id=2, product_description="Mouse", quantity=1),
    )

    rows = rows_by_key(daily_movements(frame, "batch-1", COMPUTED_AT))

    assert rows[(date(2026, 12, 1), 1, "SAIDA")] == {
        "movement_date": date(2026, 12, 1),
        "product_id": 1,
        "product_description": "Notebook",
        "movement_type": "SAIDA",
        "movements": 2,
        "units": 5,
        "revenue": Decimal("52.500000000"),
        "supplier_cost": Decimal("36.250000000"),
        "profit": Decimal("16.250000000"),
        "run_id": "batch-1",
        # collect() hands TIMESTAMP back as naive local time of the Python process
        "computed_at": COMPUTED_AT.astimezone().replace(tzinfo=None),
    }
    entrada = rows[(date(2026, 12, 1), 1, "ENTRADA")]
    assert (entrada["movements"], entrada["units"], entrada["revenue"], entrada["profit"]) == (
        1,
        10,
        None,
        None,
    )
    assert entrada["supplier_cost"] == Decimal("72.500000000")
    assert rows[(date(2026, 12, 1), 2, "SAIDA")]["product_description"] == "Mouse"
    assert len(rows) == 3


def test_keeps_all_nine_decimal_places_of_value_times_quantity(curated):
    frame = curated(
        movement("e1", utc(2026, 12, 1, 15), quantity=3, sale_value=Decimal("0.123456789")),
        movement("e2", utc(2026, 12, 1, 16), quantity=1, sale_value=Decimal("0.000000001")),
    )

    (row,) = daily_movements(frame, "b", COMPUTED_AT).collect()

    assert row["revenue"] == Decimal("0.370370368")


def test_computes_the_profit_and_never_reads_the_one_of_the_event(curated):
    # What the application published before its fix (ADR 0008): the price of one unit minus the cost of all
    frame = curated(
        movement(
            "e1",
            utc(2026, 12, 1, 15),
            quantity=5,
            sale_value=Decimal("3.50"),
            supplier_value=Decimal("1.20"),
            profit=Decimal("-2.50"),
        )
    )

    (row,) = daily_movements(frame, "b", COMPUTED_AT).collect()

    assert row["profit"] == Decimal("11.50")
    assert "profit" not in SOURCE_COLUMNS


def test_keeps_all_nine_decimal_places_of_the_profit(curated):
    # Subtracting two decimal(38,9), or multiplying a decimal(28,9), would round the ninth place away
    frame = curated(
        movement(
            "e1",
            utc(2026, 12, 1, 15),
            quantity=3,
            sale_value=Decimal("0.123456789"),
            supplier_value=Decimal("0.000000001"),
        )
    )

    (row,) = daily_movements(frame, "b", COMPUTED_AT).collect()

    assert row["profit"] == Decimal("0.370370364")


def test_counts_only_the_newest_copy_of_an_event(curated):
    frame = curated(
        movement("e1", utc(2026, 12, 1, 15), quantity=2, ingested_at=utc(2026, 12, 1, 12)),
        movement("e1", utc(2026, 12, 1, 15), quantity=9, ingested_at=utc(2026, 12, 2, 12)),
        movement("e1", utc(2026, 12, 1, 15), quantity=4, ingested_at=utc(2026, 12, 1, 6)),
    )

    (row,) = daily_movements(frame, "batch-1", COMPUTED_AT).collect()

    assert (row["movements"], row["units"]) == (1, 9)


def test_the_day_is_the_one_in_sao_paulo(curated):
    # 02:30 UTC on Dec 2 is still 23:30 of Dec 1 in Sao Paulo (UTC-3); 03:00 UTC is midnight of Dec 2
    frame = curated(
        movement("late", utc(2026, 12, 2, 2, 30)),
        movement("midnight", utc(2026, 12, 2, 3, 0)),
    )

    days = {
        row["movement_date"]: row["movements"] for row in daily_movements(frame, "b", COMPUTED_AT).collect()
    }

    assert days == {date(2026, 12, 1): 1, date(2026, 12, 2): 1}


def test_drops_user_key_and_every_column_it_does_not_aggregate(curated):
    result = daily_movements(curated(movement("e1", utc(2026, 12, 1, 15))), "b", COMPUTED_AT)

    assert "user_key" not in result.columns
    assert {"event_id", "event_ts", "ingested_at", "quantity"}.isdisjoint(result.columns)


def test_refuses_a_session_outside_utc(spark, curated):
    frame = curated(movement("e1", utc(2026, 12, 1, 15)))
    spark.conf.set("spark.sql.session.timeZone", "America/Sao_Paulo")
    try:
        with pytest.raises(SessionTimeZoneError, match="must be UTC, not America/Sao_Paulo"):
            daily_movements(frame, "b", COMPUTED_AT)
    finally:
        spark.conf.set("spark.sql.session.timeZone", "UTC")
