"""Runs the smoke-test DAG from start to finish, in this process and with no scheduler."""


def test_hello_runs_to_success(dag_bag, metadata_db):
    # dag.test() looks the DAG up in the DAG folder, so it has to be the one of dags/hello.py
    run = dag_bag.dags["hello"].test()

    assert run.state == "success"
    states = {ti.task_id: ti.state for ti in run.get_task_instances()}
    assert states == {"greet": "success", "echo": "success"}
