# Airflow 3.4 with the providers the data module uses: Kafka for ingestion, Beam and Google for the
# pipeline of ADR 0008, Amazon for the AWS side of the portfolio, plus venvs of their own for dbt-duckdb
# and Soda Core (both pin dependencies that conflict with Airflow's, so the DAGs call
# /opt/dbt-venv/bin/dbt and /opt/soda-venv/bin/soda).
# Python 3.12 matches data/pipeline (requires-python >=3.12,<3.13).
FROM apache/airflow:3.4.1-python3.12

# The base image runs as airflow, and pip must install as that user; stated here so it never drifts to root
USER airflow

COPY --chown=airflow:root requirements.txt /tmp/airflow-requirements.txt

# The packages of requirements.in (the providers, Beam, and pytest for the DAG integrity tests in tests/),
# hash-locked in requirements.txt: data/scripts/lock-airflow.sh resolves them to the versions in Airflow
# 3.4.1's constraints, except for the ones in constraint-overrides.txt and the few that those constraints do
# not list (README.md, "Dependencies"). pip checks the hash of every file it downloads, and keeps what the
# base image already has at the locked version. The first command stops the build when the lock is for
# another Airflow than the base image, which sets AIRFLOW_VERSION.
# Wheels only, so no package runs a setup script at build time, with one named exception:
# google-apitools 0.5.31 (pinned by apache-beam 2.78.0) ships a Python 2 wheel only, and its sdist, whose
# hash is in the lock, is pure Python. --no-build-isolation builds it with the setuptools of the image; by
# default pip would download the newest setuptools for that, with no hash to check it against.
RUN if ! grep -q "^apache-airflow==${AIRFLOW_VERSION} " /tmp/airflow-requirements.txt; then \
        echo "requirements.txt is not locked for Airflow ${AIRFLOW_VERSION} (data/scripts/lock-airflow.sh)" >&2; \
        exit 1; \
    fi \
    && pip install --no-cache-dir --require-hashes --only-binary :all: --no-binary google-apitools \
        --no-build-isolation -r /tmp/airflow-requirements.txt \
    && pip check \
    && rm /tmp/airflow-requirements.txt

# dbt-duckdb in its own venv, from the hash-locked data/dbt/requirements.txt (the "dbt" build context in
# docker-compose.yaml). The excel extension of DuckDB, which reads the Online Retail II workbook, is
# installed here, so a run never downloads it; profiles.yml reads DUCKDB_EXTENSION_DIRECTORY.
USER root
RUN mkdir -p /opt/dbt-venv /opt/soda-venv /opt/duckdb-extensions \
    && chown airflow:root /opt/dbt-venv /opt/soda-venv /opt/duckdb-extensions
USER airflow
ENV DUCKDB_EXTENSION_DIRECTORY=/opt/duckdb-extensions
COPY --from=dbt --chown=airflow:root requirements.txt /tmp/dbt-requirements.txt
RUN python -m venv /opt/dbt-venv \
    && /opt/dbt-venv/bin/pip install --no-cache-dir --require-hashes --only-binary :all: \
        -r /tmp/dbt-requirements.txt \
    && /opt/dbt-venv/bin/pip check \
    && /opt/dbt-venv/bin/python -c "import duckdb; \
        duckdb.connect(config={'extension_directory': '/opt/duckdb-extensions'}) \
        .execute('INSTALL excel')" \
    && chmod -R go+rX /opt/duckdb-extensions \
    && rm /tmp/dbt-requirements.txt

# Soda Core 4 with its DuckDB data source, from the hash-locked data/soda/requirements.txt (the "soda"
# build context), on the same DuckDB version as the dbt venv
COPY --from=soda --chown=airflow:root requirements.txt /tmp/soda-requirements.txt
RUN python -m venv /opt/soda-venv \
    && /opt/soda-venv/bin/pip install --no-cache-dir --require-hashes --only-binary :all: \
        -r /tmp/soda-requirements.txt \
    && /opt/soda-venv/bin/pip check \
    && rm /tmp/soda-requirements.txt
