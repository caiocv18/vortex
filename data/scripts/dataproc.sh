#!/usr/bin/env bash
# The Spark aggregate (data/spark) as a Serverless for Apache Spark batch, runtime 4.0 on the standard tier,
# against the stack of infra/terraform/gcp/data with billing (ADR 0008, Dataproc amendment).
# Submitting, following and cancelling run as pipeline-launcher; the batch itself runs as dataproc-worker.
#   submit         packs the job, shows the batch, asks for confirmation and submits ONE PAID BATCH, cut by the
#                  service after 10 minutes (--ttl); follows it to a terminal state, cancelling it if the script
#                  dies first, prints its approximate usage and cost, then empties the dependencies bucket
#   verify BATCH   rows the batch appended, and the same aggregate computed in SQL over the curated_movements
#                  rows loaded before the batch started; exits 1 on an empty result or any difference. Runs as
#                  the operator (read only)
#   clean          exits 1 while a batch or session is active; empties the dependencies bucket
# Each batch appends a full snapshot, so a second one only adds rows with its own run_id; still, never
# resubmit in a loop. Needs gcloud and bq logged in as the operator; the names come from the stack's outputs
# (AWS_PROFILE for the state).
set -euo pipefail
export LC_ALL=C

data_dir=$(cd "$(dirname "$0")/.." && pwd)
stack="$data_dir/../infra/terraform/gcp/data"
runtime=4.0
# The smallest batch the service takes: a 4-core driver and two 4-core executors, no autoscaling. Memory at the
# floor of 1 GiB per core, overhead included: a node then counts 4 x 0.6 + 4 GiB x 0.1 = 2.8 DCU, 8.4 for the
# batch, inside the project's quota of 10 DCU per region (measured on 2026-12-04). The default highmem shape
# of runtime 4.0 (31 GiB per node) would count 16.5 and be refused
properties=dataproc.tier=standard,spark.dynamicAllocation.enabled=false,spark.executor.instances=2
properties+=,spark.driver.cores=4,spark.executor.cores=4
properties+=,spark.driver.memory=3g,spark.driver.memoryOverhead=1g
properties+=,spark.executor.memory=3g,spark.executor.memoryOverhead=1g
# Runtime 4.0 makes a starter BigLake Iceberg catalog the default unless spark.sql.defaultCatalog is set, and
# refuses the batch at create without the Lakehouse API and biglake.admin for the Dataproc service agent
# (2026-12-04). The job reads and writes through the connector, never through a catalog
properties+=,spark.sql.defaultCatalog=spark_catalog
# List prices of the standard tier in us-central1 (USD), for the estimate printed after a batch; another
# region of the stack (var.region) has other prices
dcu_hour_usd=0.06
shuffle_gb_hour_usd=0.000054795

output() {
  local name=$1
  terraform -chdir="$stack" output -raw "$name"
}
die() {
  echo "dataproc: $1" >&2
  exit 1
}

load_outputs() {
  ingest=$(output ingest_project_id)
  region=$(output region)
  launcher=$(output pipeline_launcher_email)
  deps=$(output dataproc_deps_bucket)
  [[ -n "$deps" ]] || die "the stack has no dependencies bucket: no billing account"
}
as_launcher() { gcloud --quiet --project="$ingest" --impersonate-service-account="$launcher" "$@"; }

# Objects of the dependencies bucket, one per line. gcloud exits 1 on an empty bucket, as it does on a
# refusal, so only its message tells the two apart.
deps_objects() {
  local errors status=0
  errors=$(mktemp)
  as_launcher storage ls "gs://$deps/**" 2>"$errors" || status=$?
  if [[ $status -ne 0 ]] && ! grep -q 'matched no objects' "$errors"; then
    cat "$errors" >&2
    rm -f "$errors"
    return 1
  fi
  rm -f "$errors"
}

empty_deps() {
  local left
  left=$(deps_objects) || return 1
  if [[ -n "$left" ]]; then
    as_launcher storage rm "gs://$deps/**" || return 1
    left=$(deps_objects) || return 1
  fi
  if [[ -n "$left" ]]; then
    echo "dataproc: objects left in gs://$deps" >&2
    return 1
  fi
  echo "dataproc: gs://$deps is empty"
}

batch_state() {
  local batch=$1
  as_launcher dataproc batches describe "$batch" --region="$region" --format='value(state)' 2>/dev/null
}

# Names of the batches with this id: empty when the submission never created one
batch_named() {
  local batch=$1
  # The filter goes to the API, which filters on batch_id, state, create_time and labels only
  as_launcher dataproc batches list --region="$region" --filter="batch_id=$batch" --format='value(name)'
}

# Waits for a terminal state. With cancel, a batch still pending or running is cancelled on every turn
# (a refused cancel is only a message); without it, the batch is left to finish or to hit its ttl.
settle() {
  local batch=$1 cancel=$2 turns=$3 state=UNREADABLE last=""
  for ((turn = 0; turn < turns; turn++)); do
    state=$(batch_state "$batch") || state=UNREADABLE
    [[ "$state" == "$last" ]] || echo "dataproc: batch $batch is $state"
    last=$state
    case "$state" in
      SUCCEEDED | FAILED | CANCELLED) return 0 ;;
      PENDING | RUNNING)
        if [[ "$cancel" == cancel ]]; then
          as_launcher dataproc batches cancel "$batch" --region="$region" || true
        fi
        ;;
      *) ;; # cancelling, or unreadable for now: ask again
    esac
    sleep 10
  done
  return 1
}

# What the service recorded: state, configuration and the approximate usage, with its cost at list price
describe() {
  local batch=$1
  as_launcher dataproc batches describe "$batch" --region="$region" --format=json |
    jq --argjson dcu "$dcu_hour_usd" --argjson shuffle "$shuffle_gb_hour_usd" '{
      state, stateMessage, createTime, stateTime,
      runtime: .runtimeConfig.version, properties: .runtimeConfig.properties,
      serviceAccount: .environmentConfig.executionConfig.serviceAccount,
      ttl: .environmentConfig.executionConfig.ttl,
      subnetwork: .environmentConfig.executionConfig.subnetworkUri,
      usage: .runtimeInfo.approximateUsage,
      estimatedUsd: (((.runtimeInfo.approximateUsage.milliDcuSeconds // "0" | tonumber) / 1000 / 3600 * $dcu)
        + ((.runtimeInfo.approximateUsage.shuffleStorageGbSeconds // "0" | tonumber) / 3600 * $shuffle))
    }'
}

# EXIT trap of `submit`: never hides the script's own exit code, and a second Ctrl-C can't stop it
finish() {
  local submit_code=$? code names
  trap - EXIT
  trap '' INT TERM HUP
  code=$submit_code
  echo "dataproc: settling batch $batch, then cleaning; don't close the terminal" >&2
  if ! names=$(batch_named "$batch"); then
    echo "dataproc: can't tell whether batch $batch exists; NOT cleaning. Check, then run: $0 clean" >&2
    rm -rf "$work"
    [[ $code -ne 0 ]] || code=1
    exit "$code"
  fi
  if [[ -n "$names" ]]; then
    if ! settle "$batch" cancel 60; then
      echo "dataproc: batch $batch did not end; NOT cleaning. Check it, then run: $0 clean" >&2
      rm -rf "$work"
      [[ $code -ne 0 ]] || code=1
      exit "$code"
    fi
    describe "$batch" || { [[ $code -ne 0 ]] || code=1; }
    [[ "$(batch_state "$batch")" == SUCCEEDED ]] || { [[ $code -ne 0 ]] || code=1; }
  fi
  empty_deps || { [[ $code -ne 0 ]] || code=1; }
  echo "dataproc: batch=$batch submit exit code=$submit_code, exit code=$code"
  rm -rf "$work"
  exit "$code"
}

submit() {
  local answer worker subnetwork source target
  [[ $# -eq 0 ]] || die "submit takes no arguments"
  command -v jq >/dev/null || die "submit needs jq"
  load_outputs
  worker=$(output dataproc_worker_email)
  subnetwork=$(output dataproc_subnetwork)
  source=$(output curated_movements_table)
  target=$(output spark_table)
  # Also the run id written in every row: lower case, digits and hyphens, as a batch id must be
  batch="vortex-agg-$(date -u +%Y%m%dt%H%M%Sz)"
  work=$(mktemp -d)
  # A zip, not the wheel: Spark puts only .zip, .egg and .jar entries of --py-files on sys.path
  python3 -I -c 'import pathlib, sys, zipfile
src = pathlib.Path(sys.argv[2])
with zipfile.ZipFile(sys.argv[1], "w", zipfile.ZIP_DEFLATED) as pack:
    for path in sorted(src.rglob("*.py")):
        pack.write(path, path.relative_to(src.parent))' "$work/vortex_spark.zip" "$data_dir/spark/src/vortex_spark"
  local options=(
    --region="$region"
    --batch="$batch"
    --version="$runtime"
    --ttl=10m
    --subnet="$subnetwork"
    --service-account="$worker"
    --user-workload-authentication-type=SERVICE_ACCOUNT
    --deps-bucket="gs://$deps"
    --py-files="$work/vortex_spark.zip"
    --properties="$properties"
    --labels="app=vortex,run=$batch"
    --async
  )
  local job_args=(--source-table="$source" --target-table="$target" --run-id="$batch")
  printf '  %s\n' "${options[@]}" -- "${job_args[@]}"
  read -r -p "Submit this paid batch? Type submit: " answer || answer=""
  if [[ "$answer" != submit ]]; then
    rm -rf "$work"
    die "not submitted"
  fi
  trap finish EXIT
  # Without these, finish sees 0 after a signal
  trap 'exit 130' INT
  trap 'exit 143' TERM
  trap 'exit 129' HUP
  as_launcher dataproc batches submit pyspark "$data_dir/spark/main.py" "${options[@]}" -- "${job_args[@]}"
  # The ttl cuts the batch at 10 minutes; 15 leave room for the start and the cancelling
  settle "$batch" wait 90 || die "batch $batch still running after 15 minutes"
}

query() {
  bq --project_id="$ingest" --location="$region" query --nouse_legacy_sql --maximum_bytes_billed=100000000 \
    --parameter="run::$batch" "$@"
}

verify() {
  local source target result
  batch=${1:-}
  [[ "$batch" =~ ^vortex-agg-[0-9]{8}t[0-9]{6}z$ ]] || die "verify needs the id of a batch (vortex-agg-...)"
  command -v jq >/dev/null || die "verify needs jq"
  ingest=$(output ingest_project_id)
  region=$(output region)
  source=$(output curated_movements_table)
  target=$(output spark_table)
  query --format=pretty "SELECT * FROM \`$target\` WHERE run_id = @run
    ORDER BY movement_date, product_id, movement_type LIMIT 50"
  # The same aggregate in SQL: newest copy of each event, day in America/Sao_Paulo (as v_daily_sales)
  result=$(query --format=json "
    WITH spark AS (
      SELECT * EXCEPT (run_id, computed_at) FROM \`$target\` WHERE run_id = @run
    ),
    events AS (
      -- Only what the batch could see: a later load would add events or newer copies
      SELECT * FROM \`$source\`
      WHERE ingested_at <= (SELECT MAX(computed_at) FROM \`$target\` WHERE run_id = @run)
      QUALIFY ROW_NUMBER() OVER (PARTITION BY event_id ORDER BY ingested_at DESC) = 1
    ),
    bigquery AS (
      SELECT
        DATE(event_ts, 'America/Sao_Paulo') AS movement_date, product_id,
        MAX(product_description) AS product_description, movement_type,
        COUNT(*) AS movements, SUM(quantity) AS units, SUM(sale_value * quantity) AS revenue,
        SUM(supplier_value * quantity) AS supplier_cost,
        SUM((sale_value - supplier_value) * quantity) AS profit
      FROM events
      GROUP BY movement_date, product_id, movement_type
    )
    SELECT
      (SELECT COUNT(*) FROM spark) AS spark_rows,
      (SELECT COUNT(*) FROM bigquery) AS bigquery_rows,
      (SELECT COUNT(*) FROM (SELECT * FROM spark EXCEPT DISTINCT SELECT * FROM bigquery)) AS only_spark,
      (SELECT COUNT(*) FROM (SELECT * FROM bigquery EXCEPT DISTINCT SELECT * FROM spark)) AS only_bigquery")
  echo "$result"
  jq -e '.[0] | (.spark_rows | tonumber) > 0 and .spark_rows == .bigquery_rows
    and .only_spark == "0" and .only_bigquery == "0"' \
    <<<"$result" >/dev/null || die "batch $batch: the Spark rows differ from the SQL aggregate, or there are none"
  echo "dataproc: batch $batch matches the SQL aggregate"
}

clean() {
  local active
  load_outputs
  active=$(as_launcher dataproc batches list --region="$region" \
    --filter='state=PENDING OR state=RUNNING OR state=CANCELLING' --format='value(name)')
  [[ -z "$active" ]] || die "batch active, not cleaning: $active"
  # Interactive sessions are listed only by `gcloud beta`, a component this SDK may lack: the REST API instead
  active=$(curl -sfS --max-time 30 \
    -H "Authorization: Bearer $(as_launcher auth print-access-token)" \
    "https://dataproc.googleapis.com/v1/projects/$ingest/locations/$region/sessions" |
    jq -r '.sessions[]? | select(.state == "CREATING" or .state == "ACTIVE" or .state == "TERMINATING") | .name')
  [[ -z "$active" ]] || die "session active, not cleaning: $active"
  echo "dataproc: no batch or session active"
  empty_deps
}

case "${1:-}" in
  submit) submit "${@:2}" ;;
  verify) verify "${2:-}" ;;
  clean) clean ;;
  *)
    echo "usage: $0 submit | verify BATCH | clean" >&2
    exit 2
    ;;
esac
