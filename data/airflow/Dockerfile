# Airflow 3.4 with the providers the data module uses: Kafka for ingestion, Beam and Google for the
# pipeline of ADR 0008, Amazon for the AWS side of the portfolio, plus venvs of their own for dbt-duckdb
# and Soda Core (both pin dependencies that conflict with Airflow's, so the DAGs call
# /opt/dbt-venv/bin/dbt and /opt/soda-venv/bin/soda).
# Python 3.12 matches data/pipeline (requires-python >=3.12,<3.13).
FROM apache/airflow:3.4.0-python3.12

ARG AIRFLOW_VERSION=3.4.0
ARG PYTHON_VERSION=3.12

# The base image runs as airflow, and pip must install as that user; stated here so it never drifts to root
USER airflow

ADD --chown=airflow:root \
    "https://raw.githubusercontent.com/apache/airflow/constraints-${AIRFLOW_VERSION}/constraints-${PYTHON_VERSION}.txt" \
    /tmp/constraints.txt
COPY --chown=airflow:root constraint-overrides.txt /tmp/constraint-overrides.txt

# Each override replaces its package's line in the official constraints (and fails the build if the
# package is not there), so everything else stays at the versions Airflow 3.4.0 was tested with.
# Wheels only, so no package runs a setup script at build time, with one named exception:
# google-apitools 0.5.31 (pinned by apache-beam 2.77.0) ships a Python 2 wheel only, and its sdist is
# pure Python.
RUN grep -E '^[^#].*==' /tmp/constraint-overrides.txt | while IFS='=' read -r name _ version; do \
           grep -qiE "^${name}==" /tmp/constraints.txt \
           && sed -i -E "s/^${name}==.*/${name}==${version}/I" /tmp/constraints.txt \
           && grep -qx "${name}==${version}" /tmp/constraints.txt; \
       done \
    && pip install --no-cache-dir --only-binary :all: --no-binary google-apitools \
        "apache-airflow==${AIRFLOW_VERSION}" \
        apache-airflow-providers-amazon \
        apache-airflow-providers-apache-kafka \
        "apache-airflow-providers-apache-beam[google]==6.3.1" \
        "apache-airflow-providers-google==22.8.0" \
        "apache-beam[gcp]" \
        --constraint /tmp/constraints.txt \
    && pip check \
    && rm /tmp/constraints.txt /tmp/constraint-overrides.txt

# pytest for the DAG integrity tests in tests/ (README.md, "Tests"), in a layer of its own so the one
# above stays cached; pip check proves it moved none of Airflow's pins
RUN pip install --no-cache-dir --only-binary :all: pytest==9.2.0 && pip check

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
    && /opt/dbt-venv/bin/python -c "import duckdb; duckdb.connect(config={'extension_directory': '/opt/duckdb-extensions'}).execute('INSTALL excel')" \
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
