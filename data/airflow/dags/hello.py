"""Smoke-test DAG: proves the scheduler, the LocalExecutor and the Task SDK work end to end."""

from datetime import datetime

from airflow.sdk import dag, task


@dag(
    dag_id="hello",
    schedule=None,
    start_date=datetime(2026, 11, 1),
    catchup=False,
    default_args={"owner": "vortex", "retries": 0},
    tags=["vortex", "smoke"],
)
def hello():
    @task
    def greet() -> str:
        return "hello from Airflow 3.4"

    @task
    def echo(message: str) -> None:
        print(message)

    echo(greet())


hello()
