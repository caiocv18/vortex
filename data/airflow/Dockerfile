# Airflow 3.4 with the providers the data module uses: Kafka for ingestion, Beam and Google for the
# pipeline of ADR 0008, Amazon for the AWS side of the portfolio.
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
