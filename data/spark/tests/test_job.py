from unittest.mock import MagicMock

import pytest
from conftest import bigquery_schema, movement, utc
from pyspark.sql.types import LongType, StructField, StructType

from vortex_spark import job
from vortex_spark.aggregate import SOURCE_COLUMNS

SOURCE = "vortex-ingest-x.vortex_curated.curated_movements"
TARGET = "vortex-ingest-x.vortex_spark.daily_product_movements"
ARGV = ["--source-table", SOURCE, "--target-table", TARGET, "--run-id", "vortex-agg-1"]


def test_parse_args_requires_the_three_options():
    args = job.parse_args(ARGV)

    assert (args.source_table, args.target_table, args.run_id) == (SOURCE, TARGET, "vortex-agg-1")
    with pytest.raises(SystemExit):
        job.parse_args(["--source-table", SOURCE])


def test_build_session_runs_in_utc(spark):
    # getOrCreate hands back the test session, with the option applied
    session = job.build_session()

    assert session.conf.get("spark.sql.session.timeZone") == "UTC"
    assert session.conf.get("spark.sql.shuffle.partitions") == job.SHUFFLE_PARTITIONS


def test_read_source_projects_only_the_aggregate_columns():
    spark = MagicMock()
    loaded = spark.read.format.return_value.option.return_value.load.return_value

    result = job.read_source(spark, SOURCE)

    spark.read.format.assert_called_once_with("bigquery")
    spark.read.format.return_value.option.assert_called_once_with("table", SOURCE)
    loaded.select.assert_called_once_with(*SOURCE_COLUMNS)
    assert "user_key" not in SOURCE_COLUMNS
    assert result is loaded.select.return_value


def test_target_schema_reads_the_table_metadata():
    spark = MagicMock()
    loaded = spark.read.format.return_value.option.return_value.load.return_value

    assert job.target_schema(spark, TARGET) is loaded.schema
    spark.read.format.return_value.option.assert_called_once_with("table", TARGET)


def test_write_target_appends_through_the_storage_write_api_in_one_stream():
    aggregate = MagicMock()
    single = aggregate.coalesce.return_value
    writer = single.write.format.return_value

    job.write_target(aggregate, TARGET)

    aggregate.coalesce.assert_called_once_with(1)
    single.write.format.assert_called_once_with("bigquery")
    writer.option.assert_called_once_with("table", TARGET)
    writer.option.return_value.option.assert_called_once_with("writeMethod", "direct")
    writer.option.return_value.option.return_value.mode.assert_called_once_with("append")
    writer.option.return_value.option.return_value.mode.return_value.save.assert_called_once_with()


def test_check_target_accepts_the_same_columns_and_types():
    schema = bigquery_schema("spark_daily_movements")

    job.check_target(schema, TARGET, lambda: schema)


def test_check_target_refuses_a_missing_table():
    def missing():
        raise RuntimeError("Not found: Table daily_product_movements")

    with pytest.raises(job.TargetTableError, match="missing or unreadable: Not found"):
        job.check_target(bigquery_schema("spark_daily_movements"), TARGET, missing)


def test_check_target_refuses_another_schema():
    other = StructType([StructField("movement_date", LongType())])

    with pytest.raises(job.TargetTableError, match="has columns"):
        job.check_target(bigquery_schema("spark_daily_movements"), TARGET, lambda: other)


def test_run_aggregates_checks_then_writes(spark, curated):
    calls = []
    frame = curated(movement("e1", utc(2026, 12, 1, 15)), movement("e2", utc(2026, 12, 2, 15)))

    def read(session, table):
        calls.append(("read", table))
        return frame

    def schema_of(session, table):
        calls.append(("schema", table))
        return bigquery_schema("spark_daily_movements")

    def write(aggregate, table):
        calls.append(("write", table))
        assert aggregate.count() == 2

    rows = job.run(spark, job.parse_args(ARGV), utc(2026, 12, 3), read, schema_of, write)

    assert rows == 2
    assert calls == [("read", SOURCE), ("schema", TARGET), ("write", TARGET)]


def test_run_writes_nothing_when_the_target_is_wrong(spark, curated):
    write = MagicMock()

    with pytest.raises(job.TargetTableError):
        job.run(
            spark,
            job.parse_args(ARGV),
            utc(2026, 12, 3),
            lambda session, table: curated(movement("e1", utc(2026, 12, 1, 15))),
            lambda session, table: StructType([]),
            write,
        )
    write.assert_not_called()


def test_main_reports_the_rows_and_stops_the_session(monkeypatch, capsys):
    session = MagicMock()
    monkeypatch.setattr(job, "build_session", lambda: session)
    monkeypatch.setattr(job, "run", lambda spark, args, computed_at: 4)

    job.main(ARGV)

    assert capsys.readouterr().out == f"vortex_spark: appended 4 rows to {TARGET} (run vortex-agg-1)\n"
    session.stop.assert_called_once_with()


def test_main_stops_the_session_when_the_run_fails(monkeypatch):
    session = MagicMock()
    monkeypatch.setattr(job, "build_session", lambda: session)

    def fail(spark, args, computed_at):
        raise job.TargetTableError("nope")

    monkeypatch.setattr(job, "run", fail)

    with pytest.raises(job.TargetTableError):
        job.main(ARGV)
    session.stop.assert_called_once_with()
