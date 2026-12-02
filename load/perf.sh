#!/usr/bin/env bash
# Drives the main application for the load test of load/README.md. The launcher never starts the
# application on PostgreSQL, so this script does it by hand, from the jar the light mode extracted.
#
#   ./load/perf.sh env          writes load/.env with random credentials (never prints them, never replaces it)
#   ./load/perf.sh stop-h2      stops the H2 application the launcher started, and nothing else
#   ./load/perf.sh app          starts the application on perf-db with the light mode's JVM flags and a
#                               flight recording in load/results/baseline.jfr
#   ./load/perf.sh app --calibrate
#                               same, without the recording, sampling every trace and logging Hibernate's
#                               statement count per session: for counting queries, not for measuring time
#   ./load/perf.sh register     signs the load user of load/.env up in the authorization service
#   ./load/perf.sh stop         stops the application this script started (the JVM writes the recording on exit)
set -euo pipefail

load_dir=$(cd "$(dirname "$0")" && pwd)
repo_dir=$(dirname "$load_dir")
env_file="$load_dir/.env"
results_dir="$load_dir/results"
app_dir="$repo_dir/backend/vortex-application-service"
pid_file="$results_dir/app.pid"
app_url=${APP_URL:-http://localhost:8080}
auth_url=${AUTH_URL:-http://localhost:8081}

# The same flags as the light mode (JVM_BASE_FLAGS and APP_JVM_FLAGS of start-vortex.sh), so the
# numbers describe the process the project actually runs
jvm_flags=(-XX:+UseSerialGC -Xss512k -XX:ReservedCodeCacheSize=64m -XX:MaxMetaspaceSize=192m -Xmx320m)

die() {
  echo "perf: $*" >&2
  exit 1
}

load_env() {
  [[ -r "$env_file" ]] || die "$env_file not found; run ./load/perf.sh env"
  set -a
  # shellcheck disable=SC1090
  source "$env_file"
  set +a
}

# Start time of a process (field 22 of /proc/PID/stat), read after the last ")" because the
# command name may hold spaces. With the PID it tells a process from a later one that reused the number.
start_time() {
  local stat
  stat=$(cat "/proc/$1/stat" 2>/dev/null) || return 1
  stat=${stat##*) }
  # shellcheck disable=SC2086
  set -- $stat
  echo "${20}"
}

# True when the PID is alive and is the application this script starts
is_perf_app() {
  local pid=$1
  [[ -r "/proc/$pid/cmdline" ]] &&
    tr '\0' ' ' < "/proc/$pid/cmdline" | grep -q 'spring.profiles.active=dev,leve,postgres,perf'
}

wait_gone() {
  local pid=$1 i
  for ((i = 0; i < 30; i++)); do
    [[ -d "/proc/$pid" ]] || return 0
    sleep 1
  done
  return 1
}

cmd_env() {
  [[ -e "$env_file" ]] && die "$env_file already exists; refusing to replace it"
  umask 077
  # Each value in an assignment of its own: a failed openssl stops the script here, before the
  # file exists. Inside the arguments of printf the failure would pass and leave an empty password.
  local stamp db_password user_password
  stamp=$(date -u +%Y%m%d%H%M%S)
  db_password=$(openssl rand -hex 24)
  user_password=$(openssl rand -hex 16)
  # Random hex plus one character of each class the authorization service's password policy asks for
  printf 'VORTEX_DB_PASSWORD=pg-%s\nK6_USER=perf-%s\nK6_PASSWORD=%sAa1!\nK6_UID=%s\nK6_GID=%s\n' \
    "$db_password" "$stamp" "$user_password" "$(id -u)" "$(id -g)" > "$env_file"
  echo "perf: wrote $env_file"
}

# The launcher's pid file holds "PID starttime boot_id". Only a java process started from
# target/leve with that same start time is signalled.
cmd_stop_h2() {
  local file="$repo_dir/logs/backend.pid" pid="" started="" _rest=""
  [[ -r "$file" ]] || die "$file not found; is the launcher's application running?"
  read -r pid started _rest < "$file" || true
  [[ "$pid" =~ ^[0-9]+$ ]] || die "$file does not start with a PID"
  [[ "$(start_time "$pid" || true)" == "$started" ]] || die "PID $pid is not the process the launcher started"
  tr '\0' ' ' < "/proc/$pid/cmdline" | grep -q 'target/leve/' || die "PID $pid is not the light mode application"
  kill -TERM "$pid"
  wait_gone "$pid" || die "PID $pid still alive after 30 s"
  echo "perf: stopped the launcher's application (PID $pid)"
}

cmd_app() {
  local calibrate=false
  [[ "${1:-}" == "--calibrate" ]] && calibrate=true
  load_env
  [[ -n "${VORTEX_DB_PASSWORD:-}" ]] || die "VORTEX_DB_PASSWORD is empty in $env_file"

  local sdkman_init="${SDKMAN_DIR:-$HOME/.sdkman}/bin/sdkman-init.sh"
  if [[ -s "$sdkman_init" ]]; then
    set +eu
    # shellcheck disable=SC1090
    source "$sdkman_init"
    set -eu
  fi

  local jars=("$app_dir"/target/leve/*.jar)
  [[ -f "${jars[0]}" ]] || die "no jar in $app_dir/target/leve; start the light mode once (see load/README.md)"
  local key="$repo_dir/backend/vortex-authorization-service/src/main/resources/jwt/publicKey.pem"
  [[ -r "$key" ]] || die "$key not found; the launcher creates it"
  if curl -fs -o /dev/null --max-time 2 "$app_url/health"; then
    die "something already answers on $app_url; run ./load/perf.sh stop-h2 or ./load/perf.sh stop"
  fi

  # A JVM of an earlier call may still be starting, with nothing on /health yet: a second one would
  # take over the pid file and then lose the port
  local old=""
  if [[ -r "$pid_file" ]]; then
    read -r old < "$pid_file" || true
    if [[ "$old" =~ ^[0-9]+$ ]] && is_perf_app "$old"; then
      die "the application is already started (PID $old); run ./load/perf.sh stop"
    fi
  fi

  mkdir -p "$results_dir"
  # Program arguments, not environment variables: the relaxed binding would turn the underscore of
  # generate_statistics into a dot and lowercase nothing it should keep
  local extra_args=() extra_flags=()
  if $calibrate; then
    extra_args=(--management.tracing.sampling.probability=1.0
      --spring.jpa.properties.hibernate.generate_statistics=true
      --logging.level.org.hibernate.session.metrics=DEBUG)
  else
    rm -f "$results_dir/baseline.jfr"
    extra_flags=("-XX:StartFlightRecording=filename=$results_dir/baseline.jfr,settings=profile,dumponexit=true")
  fi

  # postgres after dev (the last profile wins a shared key), perf after postgres
  (
    cd "$app_dir"
    exec env MALLOC_ARENA_MAX=2 KAFKA_ENABLED=false RABBITMQ_ENABLED=false \
      VORTEX_DB_URL=jdbc:postgresql://localhost:5433/vortex VORTEX_DB_USERNAME=vortex \
      "AUTH_JWT_PUBLIC_KEY_LOCATION=$key" "AUTH_JWT_ISSUER=${JWT_ISSUER:-vortex-auth-service}" \
      VORTEX_OTEL_ENABLED=true \
      setsid nohup java "${jvm_flags[@]}" "${extra_flags[@]}" -jar "target/leve/$(basename "${jars[0]}")" \
      --spring.profiles.active=dev,leve,postgres,perf "${extra_args[@]}" < /dev/null
  ) > "$results_dir/app.log" 2>&1 &
  local pid=$!
  echo "$pid" > "$pid_file"

  local i
  for ((i = 0; i < 120; i++)); do
    if curl -fs -o /dev/null --max-time 2 "$app_url/health"; then
      echo "perf: application up on perf-db (PID $pid, log $results_dir/app.log, calibrate=$calibrate)"
      return 0
    fi
    [[ -d "/proc/$pid" ]] || die "the application exited during startup; see $results_dir/app.log"
    sleep 1
  done
  kill -TERM "$pid" 2>/dev/null || true
  rm -f "$pid_file"
  die "the application did not answer $app_url/health in 120 s and was stopped; see $results_dir/app.log"
}

cmd_register() {
  load_env
  local status
  # jq reads both from the environment: an --arg would show the password in the process list
  status=$(jq -n '{email: (env.K6_USER + "@example.com"), username: env.K6_USER,
      password: env.K6_PASSWORD, confirmPassword: env.K6_PASSWORD}' |
    curl -sS -o /dev/null -w '%{http_code}' -X POST "$auth_url/api/auth/register" \
      -H 'Content-Type: application/json' --data-binary @-)
  [[ "$status" == "201" ]] || die "register answered $status (201 expected; 400 means the user already exists or the password was refused)"
  echo "perf: registered $K6_USER"
}

cmd_stop() {
  local pid=""
  [[ -r "$pid_file" ]] || die "$pid_file not found; nothing to stop"
  read -r pid < "$pid_file" || true
  [[ "$pid" =~ ^[0-9]+$ ]] || die "$pid_file does not hold a PID"
  if [[ -d "/proc/$pid" ]]; then
    is_perf_app "$pid" || die "PID $pid is not the application this script started"
    kill -TERM "$pid"
    wait_gone "$pid" || die "PID $pid still alive after 30 s"
  fi
  rm -f "$pid_file"
  echo "perf: application stopped"
}

case "${1:-}" in
  env) cmd_env ;;
  stop-h2) cmd_stop_h2 ;;
  app) cmd_app "${2:-}" ;;
  register) cmd_register ;;
  stop) cmd_stop ;;
  *) die "usage: perf.sh env | stop-h2 | app [--calibrate] | register | stop" ;;
esac
