from __future__ import annotations

import json
from collections.abc import Iterator
from datetime import UTC, datetime
from decimal import Decimal
from pathlib import Path
from typing import Any

import pytest
from pyspark.sql import DataFrame, SparkSession
from pyspark.sql.types import (
    DataType,
    DateType,
    DecimalType,
    LongType,
    StringType,
    StructField,
    StructType,
    TimestampType,
)

SCHEMAS = Path(__file__).resolve().parents[2] / "schemas"

# How the connector maps the BigQuery types of data/schemas to Spark (NUMERIC keeps its default 38,9)
BIGQUERY_TO_SPARK: dict[str, DataType] = {
    "DATE": DateType(),
    "INT64": LongType(),
    "STRING": StringType(),
    "NUMERIC": DecimalType(38, 9),
    "TIMESTAMP": TimestampType(),
}

# The columns of curated_movements the job reads, plus user_key and profit, which it must never select
CURATED = StructType(
    [
        StructField("event_id", StringType()),
        StructField("event_ts", TimestampType()),
        StructField("ingested_at", TimestampType()),
        StructField("user_key", StringType()),
        StructField("product_id", LongType()),
        StructField("product_description", StringType()),
        StructField("movement_type", StringType()),
        StructField("quantity", LongType()),
        StructField("sale_value", DecimalType(38, 9)),
        StructField("supplier_value", DecimalType(38, 9)),
        StructField("profit", DecimalType(38, 9)),
    ]
)


def bigquery_schema(table: str) -> StructType:
    fields = json.loads((SCHEMAS / f"{table}.json").read_text(encoding="utf-8"))
    return StructType([StructField(field["name"], BIGQUERY_TO_SPARK[field["type"]]) for field in fields])


def utc(*parts: int) -> datetime:
    return datetime(*parts, tzinfo=UTC)


def movement(event_id: str, event_ts: datetime, **overrides: Any) -> dict[str, Any]:
    row: dict[str, Any] = {
        "event_id": event_id,
        "event_ts": event_ts,
        "ingested_at": utc(2026, 12, 1, 12),
        "user_key": "f" * 64,
        "product_id": 1,
        "product_description": "Notebook",
        "movement_type": "SAIDA",
        "quantity": 2,
        "sale_value": Decimal("10.50"),
        "supplier_value": Decimal("7.25"),
        "profit": Decimal("6.50"),
    }
    row.update(overrides)
    return row


@pytest.fixture(scope="session")
def spark() -> Iterator[SparkSession]:
    session = (
        SparkSession.builder.master("local[1]")
        .appName("vortex-spark-tests")
        .config("spark.ui.enabled", "false")
        .config("spark.sql.shuffle.partitions", "1")
        .config("spark.sql.session.timeZone", "UTC")
        .getOrCreate()
    )
    yield session
    session.stop()


@pytest.fixture
def curated(spark: SparkSession):
    def build(*rows: dict[str, Any]) -> DataFrame:
        return spark.createDataFrame(list(rows), CURATED)

    return build
