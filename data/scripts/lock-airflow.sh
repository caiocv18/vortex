#!/usr/bin/env bash
# Compiles data/airflow/requirements.in into requirements.txt, the hash-locked packages of the Airflow image.
# Every version comes from the constraints Airflow publishes for the release pinned in requirements.in, except
# the packages of constraint-overrides.txt. A package that neither covers keeps the version requirements.txt
# already has; to move it, pass an option of uv pip compile:
#   data/scripts/lock-airflow.sh --upgrade-package google-cloud-sql
# The hashes of a version that does not change are copied from requirements.txt too: uv asks PyPI again only
# for a package that changes or that --upgrade-package names, so a plain run neither checks nor repairs them.
# Run it after a change to requirements.in or constraint-overrides.txt. Needs uv 0.13 and installs nothing.
set -euo pipefail

cd "$(dirname "$0")/../.."
requirements=data/airflow/requirements.in
overrides=data/airflow/constraint-overrides.txt
lock=data/airflow/requirements.txt
python_version=3.12

airflow_version=$(sed -n 's/^apache-airflow==//p' "$requirements")
if [[ -z "$airflow_version" ]]; then
  echo "lock-airflow: $requirements does not pin apache-airflow" >&2
  exit 1
fi
constraints=$(curl --proto '=https' --tlsv1.2 -fsSL --retry 3 \
  "https://raw.githubusercontent.com/apache/airflow/constraints-$airflow_version/constraints-$python_version.txt")

# An override takes the place of its package's line in the constraints, since uv refuses the two together. When
# the package is not there any more, the override is stale and the script stops
while IFS='=' read -r package _; do
  # The constraints write typing_extensions and jaraco.classes; uv writes typing-extensions and jaraco-classes
  line="^$(sed -E 's/[-_.]+/[-_.]+/g' <<<"$package")=="
  if ! grep -qiE "$line" <<<"$constraints"; then
    echo "lock-airflow: $package is in $overrides but not in the constraints of Airflow $airflow_version" >&2
    exit 1
  fi
  constraints=$(grep -viE "$line" <<<"$constraints")
done < <(grep -E '^[^#].*==' "$overrides")

# Wheels only, except google-apitools (the reason is in data/airflow/Dockerfile)
uv pip compile --quiet --no-python-downloads --python-version "$python_version" \
  --python-platform x86_64-manylinux_2_28 --generate-hashes --only-binary :all: --no-binary google-apitools \
  --constraint - --constraint "$overrides" --custom-compile-command data/scripts/lock-airflow.sh \
  "$requirements" -o "$lock" "$@" <<<"$constraints"
echo "lock-airflow: $(grep -c '^[a-z0-9].*==' "$lock") packages in $lock"
