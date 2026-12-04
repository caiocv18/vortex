"""The aggregate itself, as Spark SQL expressions only.

No Python UDF on purpose: the expressions run in the JVM, so the executors need no Python code of ours, and
coverage.py, which cannot see inside a UDF, measures every line.
"""

from datetime import datetime

from pyspark.sql import Column, DataFrame, Window
from pyspark.sql import functions as F
from pyspark.sql.types import DecimalType

# The only columns read from curated_movements: user_key and every other column stay in BigQuery
SOURCE_COLUMNS = (
    "event_id",
    "event_ts",
    "ingested_at",
    "product_id",
    "product_description",
    "movement_type",
    "quantity",
    "sale_value",
    "supplier_value",
    "profit",
)
TIMEZONE = "America/Sao_Paulo"
# BigQuery NUMERIC; a wider scale would make the connector write BIGNUMERIC
MONEY = DecimalType(38, 9)
# Operands of value times quantity. decimal(38,9) times a long would need 59 digits, so Spark would cut the
# scale to 6; 27 + 10 + 1 = 38 digits keep all 9 (18 integer digits of value, 10 of quantity)
UNIT_VALUE = DecimalType(27, 9)
QUANTITY = DecimalType(10, 0)


class SessionTimeZoneError(ValueError):
    """The session time zone is not UTC, so the day of an event would shift."""


def _money(column: Column) -> Column:
    return column.cast(MONEY)


def _times_quantity(value: str) -> Column:
    return F.col(value).cast(UNIT_VALUE) * F.col("quantity").cast(QUANTITY)


def daily_movements(movements: DataFrame, run_id: str, computed_at: datetime) -> DataFrame:
    """One row per day (America/Sao_Paulo), product and movement type.

    Loads append, so an event may sit in the table more than once: like the views of vortex_analytics,
    only the newest copy of each event_id counts.
    """
    zone = movements.sparkSession.conf.get("spark.sql.session.timeZone")
    if zone != "UTC":
        # from_utc_timestamp and to_date read the session zone; anything else moves events across midnight
        raise SessionTimeZoneError(f"spark.sql.session.timeZone must be UTC, not {zone}")
    newest = Window.partitionBy("event_id").orderBy(F.col("ingested_at").desc())
    events = (
        movements.select(*SOURCE_COLUMNS)
        .withColumn("_copy", F.row_number().over(newest))
        .where(F.col("_copy") == 1)
    )
    day = F.to_date(F.from_utc_timestamp(F.col("event_ts"), TIMEZONE))
    return (
        events.groupBy(day.alias("movement_date"), "product_id", "movement_type")
        .agg(
            F.max("product_description").alias("product_description"),
            F.count(F.lit(1)).alias("movements"),
            F.sum("quantity").alias("units"),
            _money(F.sum(_times_quantity("sale_value"))).alias("revenue"),
            _money(F.sum(_times_quantity("supplier_value"))).alias("supplier_cost"),
            _money(F.sum("profit")).alias("profit"),
        )
        .select(
            "movement_date",
            "product_id",
            "product_description",
            "movement_type",
            "movements",
            "units",
            "revenue",
            "supplier_cost",
            "profit",
            F.lit(run_id).alias("run_id"),
            F.lit(computed_at).alias("computed_at"),
        )
    )
