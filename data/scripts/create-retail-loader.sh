#!/usr/bin/env bash
# Creates the user that the DAG retail_carga signs in with (retail-loader@example.com, role USER, the one
# every sign-up gets). Appends RETAIL_LOADER_USER and RETAIL_LOADER_PASSWORD to the git-ignored
# data/airflow/.env when they are not there yet, never prints the password and never touches another line.
# Run it again at will: an existing user is only checked, with a single login (five failures in 15 minutes
# would block it). Recreate the scheduler afterwards, so it reads the new values:
#   cd data/airflow && docker compose up -d airflow-scheduler
# Env: VORTEX_AUTH_URL (default http://localhost:8081), AIRFLOW_ENV_FILE (default data/airflow/.env).
set -euo pipefail

auth=${VORTEX_AUTH_URL:-http://localhost:8081}
data_dir=$(cd "$(dirname "$0")/.." && pwd)
env_file=${AIRFLOW_ENV_FILE:-$data_dir/airflow/.env}

if [[ ! -f "$env_file" ]]; then
  echo "create-retail-loader: $env_file does not exist; create it first (data/airflow/README.md)" >&2
  exit 1
fi

value_of() {
  local name=$1
  sed -n "s/^$name=//p" "$env_file" | tail -n 1
}

# POST a JSON body read from stdin, so it never shows up in the process list. Prints only the status, 000
# when nobody answered
post() {
  local path=$1
  curl -sS --max-time 30 -o /dev/null -w '%{http_code}' -X POST "$auth$path" \
    -H 'Content-Type: application/json' --data-binary @- || true
}

# The file is about to hold a password, or already does
chmod 600 "$env_file"
user=$(value_of RETAIL_LOADER_USER)
password=$(value_of RETAIL_LOADER_PASSWORD)
if [[ -z "$user" && -z "$password" ]]; then
  user=retail-loader
  # Random hex plus one of each class the authorization service's password policy requires. Nothing here is
  # special to Compose, which would expand a dollar sign
  password="$(openssl rand -hex 24)Aa1!"
  # Written before the sign-up: a user whose password was lost could never sign in again
  printf '\n# User of the DAG retail_carga (data/scripts/create-retail-loader.sh)\nRETAIL_LOADER_USER=%s\nRETAIL_LOADER_PASSWORD=%s\n' \
    "$user" "$password" >>"$env_file"
  echo "create-retail-loader: wrote the credentials of $user to $env_file"
elif [[ -z "$user" || -z "$password" ]]; then
  echo "create-retail-loader: $env_file has only one of RETAIL_LOADER_USER and RETAIL_LOADER_PASSWORD" >&2
  exit 1
fi

# The values go through jq's environment, not its arguments
export LOADER_USER=$user LOADER_PASSWORD=$password
status=$(jq -n '{email: (env.LOADER_USER + "@example.com"), username: env.LOADER_USER,
  password: env.LOADER_PASSWORD, confirmPassword: env.LOADER_PASSWORD}' | post /api/auth/register)
case "$status" in
  201) echo "create-retail-loader: $user signed up" ;;
  400)
    # Already registered, most likely: one login tells whether the password of .env is still the right one
    status=$(jq -n '{identifier: env.LOADER_USER, password: env.LOADER_PASSWORD}' | post /api/auth/login)
    if [[ "$status" != 200 ]]; then
      echo "create-retail-loader: $user exists but the password in $env_file does not open it (HTTP $status);" \
        "set another RETAIL_LOADER_USER there" >&2
      exit 1
    fi
    echo "create-retail-loader: $user already exists and signs in"
    ;;
  *)
    echo "create-retail-loader: sign-up failed with HTTP $status; is the Vortex up at $auth?" >&2
    exit 1
    ;;
esac
