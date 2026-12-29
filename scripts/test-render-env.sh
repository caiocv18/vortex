#!/bin/bash
# Tests of infra/cloud/render-env.sh with a stand-in aws: no AWS account, Docker or root. Runs in the launcher check.
#
# Each case runs a copy of the script in a temporary folder. The stand-in aws answers get-parameter from a folder with
# one file per parameter, and the stand-in chown records its arguments, because only root can hand a file to UID 185
# (scripts/test-cloud-stack.sh runs the same script as root and checks the real owner).
#
# Usage: bash scripts/test-render-env.sh   (exits 1 when a check fails)
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SCRIPT="$ROOT/infra/cloud/render-env.sh"
COMPOSE="$ROOT/infra/cloud/compose.yml"

PASS=0
FAIL=0
ok() { PASS=$((PASS + 1)); printf '  ✅ %s\n' "$1"; }
nok() { FAIL=$((FAIL + 1)); printf '  ❌ %s\n' "$1"; }
check() {
  local desc=$1
  shift
  if "$@"; then ok "$desc"; else nok "$desc"; fi
}
refute() {
  local desc=$1
  shift
  if "$@"; then nok "$desc"; else ok "$desc"; fi
}
# For a run that has to stop: the message must be the script's own, or a script that is not there would pass
stops() {
  local dir=$1
  ! render "$@" && grep -q '^render-env: ' "$dir/output"
}

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

mkdir "$WORK/bin"
cat >"$WORK/bin/aws" <<'EOF'
#!/bin/bash
# get-parameter only, with the messages and exit code of the real CLI
echo "$*" >>"$FAKE_AWS/calls"
[[ "$1 $2" == "ssm get-parameter" ]] || { echo "unexpected call: $*" >&2; exit 252; }
[[ " $* " == *" --with-decryption "* ]] || { echo "without --with-decryption the value comes encrypted" >&2; exit 252; }
if [[ -f "$FAKE_AWS/denied" ]]; then
  echo "An error occurred (AccessDeniedException) when calling the GetParameter operation: not authorized" >&2
  exit 254
fi
while [[ $# -gt 0 && "$1" != --name ]]; do shift; done
file="$FAKE_AWS/parameters/${2#/vortex/prd/}"
if [[ ! -f "$file" ]]; then
  echo "An error occurred (ParameterNotFound) when calling the GetParameter operation: " >&2
  exit 254
fi
cat "$file"
echo
EOF
cat >"$WORK/bin/chown" <<'EOF'
#!/bin/bash
echo "$*" >>"$FAKE_AWS/chown"
EOF
chmod +x "$WORK/bin/aws" "$WORK/bin/chown"

hex() {
  local bytes=$1
  od -An -N"$bytes" -tx1 /dev/urandom | tr -d ' \n'
}

# A new folder with a copy of the script and a value for every parameter. The PEM bodies are random text: the script
# checks only their markers.
new_case() {
  local dir="$WORK/$1" name
  mkdir -p "$dir/cloud" "$dir/parameters"
  cp "$SCRIPT" "$dir/cloud/" 2>/dev/null
  for name in POSTGRES_PASSWORD VORTEX_AUTH_DB_PASSWORD VORTEX_DB_PASSWORD ALERTING_DB_PASSWORD TURNWARD_DB_PASSWORD \
    VORTEX_CHAT_DB_PASSWORD JWT_SECRET ORIGIN_VERIFY_SECRET; do
    printf '%s' "$(hex 32)" >"$dir/parameters/$name"
  done
  printf 'arn:aws:sns:us-east-1:000000000000:vortex-events' >"$dir/parameters/VORTEX_SNS_TOPICO_EVENTOS"
  printf 'https://otlp.invalid/otlp' >"$dir/parameters/GRAFANA_CLOUD_OTLP_ENDPOINT"
  printf '123456' >"$dir/parameters/GRAFANA_CLOUD_INSTANCE_ID"
  printf 'glc_%s+/==' "$(hex 16)" >"$dir/parameters/GRAFANA_CLOUD_API_TOKEN"
  for name in PRIVATE PUBLIC; do
    printf -- '-----BEGIN %s KEY-----\n%s\n-----END %s KEY-----' "$name" "$(hex 24)" "$name" \
      >"$dir/parameters/AUTH_JWT_${name}_KEY"
  done
  printf '%s' "$dir"
}

# render <case folder> [bash options]: runs the copy with the stand-ins, everything it prints goes to output
render() {
  local dir=$1
  shift
  FAKE_AWS="$dir" PATH="$WORK/bin:$PATH" bash "$@" "$dir/cloud/render-env.sh" >"$dir/output" 2>&1
}

value() {
  local dir=$1 name=$2
  cat "$dir/parameters/$name"
}

# No line of any parameter shows up in what the script printed
output_has_no_value() {
  local dir=$1 file line
  for file in "$dir"/parameters/*; do
    while IFS= read -r line || [[ -n "$line" ]]; do
      if [[ -n "$line" && "$line" != -----* ]] && grep -qF -- "$line" "$dir/output"; then
        printf '      %s is in the output\n' "$(basename "$file")"
        return 1
      fi
    done <"$file"
  done
}

mode_is() {
  local file=$1 mode=$2
  [[ "$(stat -c %a "$file" 2>/dev/null)" == "$mode" ]]
}
# folder_has <case folder> <names>: these entries under cloud/ and no other, not even a temporary one
folder_has() {
  local dir=$1 names=$2
  [[ "$(cd "$dir/cloud" && find . -mindepth 1 | LC_ALL=C sort | tr '\n' ' ')" == "$names " ]]
}
nothing_written() {
  local dir=$1
  folder_has "$dir" ./render-env.sh
}

echo "== every parameter present"
dir=$(new_case complete)
check "exits 0" render "$dir"
check ".env has mode 600" mode_is "$dir/cloud/.env" 600
check "the private key has mode 400" mode_is "$dir/cloud/keys/privateKey.pem" 400
check "the public key has mode 400" mode_is "$dir/cloud/keys/publicKey.pem" 400
check "both keys go to UID 185, and nothing else does" \
  test "$(grep -c '^185:185 .*privateKey.pem .*publicKey.pem$' "$dir/chown" 2>/dev/null) $(wc -l 2>/dev/null <"$dir/chown")" = "1 1"
check "the private key file is the parameter plus a final newline" \
  cmp -s "$dir/cloud/keys/privateKey.pem" <(value "$dir" AUTH_JWT_PRIVATE_KEY; echo)
check "the public key file is the parameter plus a final newline" \
  cmp -s "$dir/cloud/keys/publicKey.pem" <(value "$dir" AUTH_JWT_PUBLIC_KEY; echo)
check ".env has the password of the parameter" \
  grep -qxF "VORTEX_DB_PASSWORD='$(value "$dir" VORTEX_DB_PASSWORD)'" "$dir/cloud/.env"
basic_auth=$(sed -n "s/^GRAFANA_CLOUD_BASIC_AUTH='\(.*\)'$/\1/p" "$dir/cloud/.env" 2>/dev/null)
check "and the instance id and the token as one basic auth value" \
  test "$(base64 -d <<<"$basic_auth")" = "123456:$(value "$dir" GRAFANA_CLOUD_API_TOKEN)"
refute "which is not in the output" grep -qF -- "${basic_auth:-render-env}" "$dir/output"
refute "the keys are not in .env" grep -q 'KEY-----' "$dir/cloud/.env"
check "prints no value" output_has_no_value "$dir"
check "leaves nothing else behind" \
  folder_has "$dir" "./.env ./keys ./keys/privateKey.pem ./keys/publicKey.pem ./render-env.sh"

dir=$(new_case traced)
render "$dir" -x
check "prints no value under bash -x either" output_has_no_value "$dir"

echo "== a parameter is missing"
dir=$(new_case missing)
rm "$dir/parameters/VORTEX_DB_PASSWORD" "$dir/parameters/AUTH_JWT_PUBLIC_KEY"
check "stops with an error" stops "$dir"
check "names the first missing parameter" grep -q '/vortex/prd/VORTEX_DB_PASSWORD' "$dir/output"
check "names the second one in the same run" grep -q '/vortex/prd/AUTH_JWT_PUBLIC_KEY' "$dir/output"
check "writes no file" nothing_written "$dir"
check "prints no value" output_has_no_value "$dir"

dir=$(new_case kept)
render "$dir"
cp "$dir/cloud/.env" "$dir/before" 2>/dev/null
rm "$dir/parameters/JWT_SECRET"
printf '%s' "$(hex 32)" >"$dir/parameters/POSTGRES_PASSWORD"
check "a later run with one missing stops too" stops "$dir"
check "and keeps the previous .env" cmp -s "$dir/cloud/.env" "$dir/before"

echo "== AWS refuses the call"
dir=$(new_case denied)
touch "$dir/denied"
check "stops with an error" stops "$dir"
check "shows the reason AWS gave" grep -q AccessDeniedException "$dir/output"
check "stops at the first call" test "$(wc -l 2>/dev/null <"$dir/calls")" = 1
check "writes no file" nothing_written "$dir"

echo "== values the files or the services could not take"
cases=0
refused() {
  local desc=$1 name=$2 content=$3 dir
  cases=$((cases + 1))
  dir=$(new_case "bad-$cases")
  printf '%b' "$content" >"$dir/parameters/$name"
  check "$desc: stops with an error" stops "$dir"
  check "$desc: names the parameter" grep -q "/vortex/prd/$name is not" "$dir/output"
  check "$desc: writes no file" nothing_written "$dir"
}
refused "an empty value" GRAFANA_CLOUD_INSTANCE_ID ''
refused "a value with two lines" GRAFANA_CLOUD_API_TOKEN 'one\ntwo'
refused "text that is not a topic" VORTEX_SNS_TOPICO_EVENTOS "vortex-events'"
refused "an endpoint without TLS" GRAFANA_CLOUD_OTLP_ENDPOINT 'http://localhost:4318'
refused "a short secret" ORIGIN_VERIFY_SECRET 'short'
refused "a secret that would break out of the nginx string" ORIGIN_VERIFY_SECRET \
  '0123456789012345678901234567890123456789\\"; }'
refused "a private key in the place of the public one" AUTH_JWT_PUBLIC_KEY \
  '-----BEGIN PRIVATE KEY-----\nabcd\n-----END PRIVATE KEY-----'

echo "== the same names everywhere"
required=$(grep -oE '\$\{[A-Z_]+:\?' "$COMPOSE" 2>/dev/null | tr -d '${:?' | sort -u)
written=$(sed -n "s/^\([A-Z_]*\)='.*/\1/p" "$WORK/complete/cloud/.env" 2>/dev/null | sort -u)
check "compose.yml requires the values that .env has, no more and no less" \
  test -n "$required" -a "$required" = "$written"
for path in .env keys/privateKey.pem keys/publicKey.pem; do
  check "git ignores infra/cloud/$path" git -C "$ROOT" check-ignore -q "infra/cloud/$path"
done

echo
echo "$PASS passed, $FAIL failed"
[[ $FAIL -eq 0 ]]
