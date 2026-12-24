"""The batch: read curated_movements, aggregate, append to the Spark table.

Both sides go through the spark-bigquery connector that the runtime ships: the read through the Storage Read
API, the write through the Storage Write API (writeMethod=direct), which appends without a load job and
without touching the table's schema. The connector's createDisposition=CREATE_NEVER does not guard that
write path, so the job reads the target's schema first and stops when the table is missing or differs.
"""

import argparse
from collections.abc import Callable, Sequence
from datetime import UTC, datetime

from pyspark.sql import DataFrame, SparkSession
from pyspark.sql.types import StructType

from vortex_spark.aggregate import SOURCE_COLUMNS, daily_movements


class TargetTableError(RuntimeError):
    """The target table is missing, unreadable or has another schema; nothing was written."""


def parse_args(argv: Sequence[str] | None = None) -> argparse.Namespace:
    parser = argparse.ArgumentParser(prog="vortex_spark", description=__doc__)
    parser.add_argument("--source-table", required=True, help="project.dataset.table of curated_movements")
    parser.add_argument(
        "--target-table", required=True, help="project.dataset.table the aggregate appends to"
    )
    parser.add_argument("--run-id", required=True, help="Batch id, written in every row")
    return parser.parse_args(argv)


# A few thousand events: Spark's default of 200 shuffle partitions only multiplies tasks
SHUFFLE_PARTITIONS = "4"


def build_session() -> SparkSession:
    # UTC, so the day of an event is computed only by the explicit America/Sao_Paulo conversion
    return (
        SparkSession.builder.appName("vortex-daily-movements")
        .config("spark.sql.session.timeZone", "UTC")
        .config("spark.sql.shuffle.partitions", SHUFFLE_PARTITIONS)
        .getOrCreate()
    )


def read_source(spark: SparkSession, table: str) -> DataFrame:
    # The projection reaches the read session, so BigQuery never sends user_key
    return spark.read.format("bigquery").option("table", table).load().select(*SOURCE_COLUMNS)


def target_schema(spark: SparkSession, table: str) -> StructType:
    # Metadata only (tables.get): no read session is opened until an action runs
    return spark.read.format("bigquery").option("table", table).load().schema


def write_target(aggregate: DataFrame, table: str) -> None:
    # One partition, one write stream. The direct write opens a stream per partition and commits them all
    # at the end: one batch opened 839 streams in 9 minutes, and the ttl cut it before the commit (ADR 0008)
    (
        aggregate.coalesce(1)
        .write.format("bigquery")
        .option("table", table)
        .option("writeMethod", "direct")
        .mode("append")
        .save()
    )


def check_target(expected: StructType, table: str, read_schema: Callable[[], StructType]) -> None:
    try:
        actual = read_schema()
    except Exception as error:  # Py4J wraps the connector's errors; any of them means "don't write"
        raise TargetTableError(f"{table} is missing or unreadable: {error}") from error
    want = [(field.name, field.dataType) for field in expected.fields]
    have = [(field.name, field.dataType) for field in actual.fields]
    if want != have:
        raise TargetTableError(f"{table} has columns {have}, the aggregate has {want}")


def run(
    spark: SparkSession,
    args: argparse.Namespace,
    computed_at: datetime,
    read: Callable[[SparkSession, str], DataFrame] = read_source,
    schema_of: Callable[[SparkSession, str], StructType] = target_schema,
    write: Callable[[DataFrame, str], None] = write_target,
) -> int:
    aggregate = daily_movements(read(spark, args.source_table), args.run_id, computed_at).cache()
    check_target(aggregate.schema, args.target_table, lambda: schema_of(spark, args.target_table))
    write(aggregate, args.target_table)
    return aggregate.count()


def main(argv: Sequence[str] | None = None) -> None:
    args = parse_args(argv)
    spark = build_session()
    try:
        rows = run(spark, args, datetime.now(UTC))
        print(f"vortex_spark: appended {rows} rows to {args.target_table} (run {args.run_id})")
    finally:
        spark.stop()
