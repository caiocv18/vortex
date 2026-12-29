#!/bin/bash
# Starts the stack of infra/cloud on this machine, checks it through the gateway and removes it.
#
# It works on a copy of infra/cloud in a temporary folder. render-env.sh runs there as root, in a container, against a
# stand-in aws whose values were generated a moment before, so compose.yml starts from the same files the instance gets.
# Nothing reaches AWS or Grafana Cloud.
#
# What differs from the instance (an override written below):
#   - app and alerting call a stand-in SNS and SQS on this machine (Moto), over plain HTTP and with made-up credentials;
#   - a port already taken on this machine moves to a free one;
#   - the authorization image, with AUTH_IMAGE.
#
# Usage: scripts/test-cloud-stack.sh   (exits 1 when a check fails)
#   AUTH_IMAGE=<image>   authorization image to run instead of the one in compose.yml, such as a local build
#   REQUESTS=<n>         reads made between the two memory tables (default 400), plus a tenth of that in movements
#
# Needs Docker with Compose v2, curl, jq, openssl and ss.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# No "vortex" in the name: start-vortex.sh stops every container that has it
PROJECT=cloud-stack-test
MOTO_IMAGE=motoserver/moto:5.2.7
REQUESTS=${REQUESTS:-400}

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
die() {
  printf 'test-cloud-stack: %s\n' "$*" >&2
  exit 1
}

for tool in docker curl jq openssl ss; do
  command -v "$tool" >/dev/null || die "$tool is not in PATH"
done
[[ -f "$ROOT/infra/cloud/compose.yml" ]] || die "infra/cloud/compose.yml does not exist"

WORK=$(mktemp -d)
DB_IMAGE=$(sed -n 's/^ *image: *\(pgvector.*\)$/\1/p' "$ROOT/infra/cloud/compose.yml")

compose() {
  docker compose --project-name "$PROJECT" --project-directory "$WORK/cloud" \
    -f "$WORK/cloud/compose.yml" -f "$WORK/override.yml" "$@"
}

# shellcheck disable=SC2329  # called by the trap below
cleanup() {
  if [[ $FAIL -gt 0 ]]; then
    compose logs --no-color >"${TMPDIR:-/tmp}/$PROJECT.log" 2>&1
    echo "the logs of the containers are in ${TMPDIR:-/tmp}/$PROJECT.log"
  fi
  compose down --volumes --remove-orphans --timeout 20 >/dev/null 2>&1
  docker rm -f "$PROJECT-aws" >/dev/null 2>&1
  # keys/ belongs to root and UID 185
  docker run --rm --network none -v "$WORK:/work" --entrypoint rm "$DB_IMAGE" -rf /work/cloud/keys >/dev/null 2>&1
  rm -rf "$WORK"
}
trap cleanup EXIT

# ----------------------------------------------------------------------------
echo "== files from a stand-in Parameter Store"
cp -r "$ROOT/infra/cloud" "$WORK/cloud"
rm -rf "$WORK/cloud/.env" "$WORK/cloud/keys"
mkdir -p "$WORK/parameters" "$WORK/bin"
parameter() {
  local name=$1 text=$2
  printf '%s' "$text" >"$WORK/parameters/$name"
}
for name in POSTGRES_PASSWORD VORTEX_AUTH_DB_PASSWORD VORTEX_DB_PASSWORD ALERTING_DB_PASSWORD TURNWARD_DB_PASSWORD \
  VORTEX_CHAT_DB_PASSWORD JWT_SECRET ORIGIN_VERIFY_SECRET; do
  parameter "$name" "$(openssl rand -hex 32)"
done
parameter VORTEX_SNS_TOPICO_EVENTOS arn:aws:sns:us-east-1:000000000000:vortex-events
# .invalid never resolves, so the collector behaves as in an outage of Grafana Cloud
parameter GRAFANA_CLOUD_OTLP_ENDPOINT https://otlp.invalid/otlp
parameter GRAFANA_CLOUD_INSTANCE_ID 123456
parameter GRAFANA_CLOUD_API_TOKEN "glc_$(openssl rand -hex 32)"
parameter AUTH_JWT_PRIVATE_KEY "$(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null)"
parameter AUTH_JWT_PUBLIC_KEY "$(openssl pkey -pubout <"$WORK/parameters/AUTH_JWT_PRIVATE_KEY")"
cat >"$WORK/bin/aws" <<'EOF'
#!/bin/bash
while [[ $# -gt 0 && "$1" != --name ]]; do shift; done
cat "/work/parameters/${2#/vortex/prd/}"
EOF
chmod +x "$WORK/bin/aws"

# As root, like on the instance. .env then goes to the caller, who runs Compose here
docker run --rm --network none -v "$WORK:/work" --entrypoint bash "$DB_IMAGE" -c '
  PATH=/work/bin:$PATH /work/cloud/render-env.sh || exit 1
  stat -c "%n %a %u" /work/cloud/.env /work/cloud/keys/*
  chown "$1" /work/cloud/.env' _ "$(id -u):$(id -g)" >"$WORK/render.out" 2>&1 || {
  cat "$WORK/render.out"
  die "render-env.sh failed"
}
check ".env has mode 600 and belongs to root" grep -qx '/work/cloud/.env 600 0' "$WORK/render.out"
check "the private key has mode 400 and belongs to UID 185" \
  grep -qx '/work/cloud/keys/privateKey.pem 400 185' "$WORK/render.out"
check "the public key has mode 400 and belongs to UID 185" \
  grep -qx '/work/cloud/keys/publicKey.pem 400 185' "$WORK/render.out"

# A value of the caller's shell would win over .env
while IFS= read -r name; do unset "$name"; done < <(ls "$WORK/parameters")
value() {
  local name=$1
  cat "$WORK/parameters/$name"
}

# free_port <preferred>: that port, or the first free one from 20000 on
free_port() {
  local port=$1
  while [[ -n "$(ss -ltnH "sport = :$port")" ]]; do
    port=$((port < 20000 ? 20000 + $1 : port + 1))
  done
  echo "$port"
}
GATEWAY_PORT=$(free_port 443)
APP_PORT=$(free_port 8080)
AUTH_PORT=$(free_port 8081)
ALERTING_PORT=$(free_port 8082)
DB_PORT=$(free_port 5432)
OTLP_PORT=$(free_port 4318)
AWS_PORT=$(free_port 5000)
export GATEWAY_PORT APP_PORT AUTH_PORT ALERTING_PORT DB_PORT OTLP_PORT
echo "  ports: gateway $GATEWAY_PORT, app $APP_PORT, auth $AUTH_PORT, alerting $ALERTING_PORT, db $DB_PORT, OTLP $OTLP_PORT"

{
  echo "services:"
  [[ -z "${AUTH_IMAGE:-}" ]] || printf '  auth:\n    image: %s\n' "$AUTH_IMAGE"
  for service in app alerting; do
    printf '  %s:\n    environment:\n' "$service"
    printf '      %s\n' "AWS_ENDPOINT_URL: http://127.0.0.1:$AWS_PORT" 'AWS_ACCESS_KEY_ID: test' \
      'AWS_SECRET_ACCESS_KEY: test'
  done
} >"$WORK/override.yml"

# ----------------------------------------------------------------------------
echo "== compose.yml"
check "docker compose config accepts it" compose config --quiet
limits=$(compose config --format json | jq '[.services[].mem_limit | tonumber] | add / 1048576')
echo "  the memory limits add up to $limits MiB"
check "every service has a limit, and they add up to 1430 MiB at most" \
  test "$(compose config --format json | jq '[.services[] | has("mem_limit")] | all')" = true -a "$limits" -le 1430
without_secret() {
  sed '/^ORIGIN_VERIFY_SECRET=/d' "$WORK/cloud/.env" >"$WORK/incomplete.env"
  compose --env-file "$WORK/incomplete.env" config --quiet >"$WORK/incomplete.out" 2>&1
}
refute "a missing secret stops Compose" without_secret
check "which names it" grep -q ORIGIN_VERIFY_SECRET "$WORK/incomplete.out"

# ----------------------------------------------------------------------------
echo "== stand-in SNS and SQS"
# aws_call <sns|sqs> <parameters>: the signature only tells Moto which service the call is for
aws_call() {
  local service=$1
  shift
  curl -sf -m 10 -o /dev/null --aws-sigv4 "aws:amz:us-east-1:$service" --user test:test "$@" \
    "http://127.0.0.1:$AWS_PORT/"
}
# The topic, the queues and the subscription of infra/terraform/demo/messaging.tf
create_messaging() {
  local queue
  aws_call sns -d Action=CreateTopic -d Name=vortex-events || return 1
  for queue in vortex-movimento-estoque-queue vortex-notificacao-estoque-queue vortex-auditoria-queue \
    vortex-alerting-movimentos; do
    aws_call sqs -d Action=CreateQueue -d "QueueName=$queue" || return 1
  done
  aws_call sns -d Action=Subscribe -d Protocol=sqs -d "TopicArn=$(value VORTEX_SNS_TOPICO_EVENTOS)" \
    -d Endpoint=arn:aws:sqs:us-east-1:000000000000:vortex-alerting-movimentos \
    -d Attributes.entry.1.key=RawMessageDelivery -d Attributes.entry.1.value=true \
    -d Attributes.entry.2.key=FilterPolicy \
    --data-urlencode 'Attributes.entry.2.value={"eventType":["MOVIMENTO_ESTOQUE"]}'
}
docker rm -f "$PROJECT-aws" >/dev/null 2>&1
docker run -d --name "$PROJECT-aws" -p "127.0.0.1:$AWS_PORT:5000" -e MOTO_ACCOUNT_ID=000000000000 "$MOTO_IMAGE" \
  >"$WORK/aws.out" 2>&1 || die "Moto did not start: $(<"$WORK/aws.out")"
curl -sf -o /dev/null --retry 30 --retry-delay 1 --retry-all-errors "http://127.0.0.1:$AWS_PORT/moto-api/" ||
  die "Moto does not answer"
check "the topic, the queues and the subscription exist" create_messaging

# ----------------------------------------------------------------------------
echo "== start"
compose down --volumes --remove-orphans >/dev/null 2>&1
started=$SECONDS
if ! compose up --detach --wait --wait-timeout 480 >"$WORK/up.out" 2>&1; then
  tail -n 20 "$WORK/up.out"
  compose ps --all
  nok "the stack did not become healthy"
  exit 1
fi
ok "every service is healthy after $((SECONDS - started)) s"

GATEWAY="http://127.0.0.1:$GATEWAY_PORT"
SECRET=$(value ORIGIN_VERIFY_SECRET)
# request <curl arguments>: prints the status and leaves the body in $WORK/body
request() { curl -s -m 30 -o "$WORK/body" -w '%{http_code}' "$@"; }
# through <viewer address> <path> <curl arguments>: as CloudFront would send it, with the viewer at the end of the header
through() {
  local viewer=$1 path=$2
  shift 2
  request -H "X-Origin-Verify: $SECRET" -H "X-Forwarded-For: $viewer" "$@" "$GATEWAY$path"
}
json() { printf 'Content-Type: application/json'; }
expect() {
  local desc=$1 expected=$2 actual=$3
  if [[ "$actual" =~ ^($expected)$ ]]; then
    ok "$desc: $actual"
  else
    nok "$desc: $actual instead of $expected ($(head -c 200 "$WORK/body" 2>/dev/null))"
  fi
}

# ----------------------------------------------------------------------------
echo "== only CloudFront gets in"
expect "GET /api/health without X-Origin-Verify" 403 "$(request "$GATEWAY/api/health")"
expect "GET /api/produtos without it" 403 "$(request "$GATEWAY/api/produtos")"
expect "POST /api/auth/login without it" 403 "$(request -H "$(json)" -d '{}' "$GATEWAY/api/auth/login")"
expect "with an empty one" 403 "$(request -H 'X-Origin-Verify;' "$GATEWAY/api/health")"
expect "with a wrong one" 403 "$(request -H "X-Origin-Verify: ${SECRET}0" "$GATEWAY/api/health")"
expect "GET /api/health with it" 200 "$(through 203.0.113.10 /api/health)"
check "answered by the /health of the application service" grep -q 'up and running' "$WORK/body"
expect "GET /api/produtos with it and no token" 401 "$(through 203.0.113.10 /api/produtos)"

# ----------------------------------------------------------------------------
echo "== sign-up, sign-in and the API"
user="demo$(openssl rand -hex 4)"
password="Aa1!$(openssl rand -hex 12)"
credentials=$(jq -nc --arg id "$user@example.com" --arg p "$password" '{identifier: $id, password: $p}')
expect "sign-up from login.caiocv.dev" 201 "$(through 203.0.113.10 /api/auth/register -H "$(json)" \
  -H 'Origin: https://login.caiocv.dev' -d "$(jq -nc --arg u "$user" --arg p "$password" \
  '{email: ($u + "@example.com"), username: $u, password: $p, confirmPassword: $p}')")"
expect "sign-in from login.caiocv.dev" 200 "$(through 203.0.113.10 /api/auth/login -H "$(json)" \
  -H 'Origin: https://login.caiocv.dev' -d "$credentials")"
token=$(jq -r '.data.accessToken // empty' "$WORK/body")
refresh=$(jq -r '.data.refreshToken // empty' "$WORK/body")
roles=$(jq -c '.data.user.roles' "$WORK/body")
check "both tokens came with it" test -n "$token" -a -n "$refresh"
bearer="Authorization: Bearer $token"
expect "sign-in from an origin outside the list" 403 "$(through 203.0.113.10 /api/auth/login -H "$(json)" \
  -H 'Origin: https://example.org' -d "$credentials")"
# The calls of the main app, which start with a refresh. A browser sends Origin in every POST, even to the address of
# its own page. The authorization service has both origins in its list. The application service has no list, so it does
# not look at the origin; a list without https://caiocv.dev would refuse the app
expect "token refresh from caiocv.dev" 200 "$(through 203.0.113.10 /api/auth/refresh -H "$(json)" \
  -H 'Origin: https://caiocv.dev' -d "$(jq -nc --arg t "$refresh" '{refreshToken: $t}')")"
expect "GET /api/produtos with the token, from caiocv.dev" 200 "$(through 203.0.113.10 /api/produtos -H "$bearer" \
  -H 'Origin: https://caiocv.dev')"
check "with the products of the seed" test "$(jq '.page.totalElements' "$WORK/body")" -gt 0
expect "GET /api/movimentos" 200 "$(through 203.0.113.10 /api/movimentos -H "$bearer")"
expect "GET /api/relatorios/lucro-por-produto" 200 \
  "$(through 203.0.113.10 /api/relatorios/lucro-por-produto -H "$bearer")"

echo "== a new account only reads"
check "its role is VIEWER (it has $roles)" test "$roles" = '["VIEWER"]'
product=$(jq -nc '{descricao: "Created by the test", valorFornecedor: 1.5, quantidadeEmEstoque: 1, tipoProdutoId: 1}')
expect "POST /api/produtos" 403 "$(through 203.0.113.10 /api/produtos -H "$bearer" -H "$(json)" -d "$product")"
check "refused by the application service, not by the gateway" \
  test "$(jq -r '"\(.status) \(.path)"' "$WORK/body" 2>/dev/null)" = '403 /api/produtos'

# ----------------------------------------------------------------------------
echo "== what stays closed"
for path in /swagger-ui.html /swagger-ui/index.html /v3/api-docs /q/swagger-ui /q/health /actuator/health /mcp / \
  /api/auth/%2e%2e/%2e%2e/q/health; do
  expect "gateway $path" 404 "$(through 203.0.113.10 "$path" --path-as-is -H "$bearer")"
done
expect "gateway /api/test/public without a token" '401|403|404' "$(through 203.0.113.10 /api/test/public)"
expect "gateway /api/test/public with a token" '401|403|404' \
  "$(through 203.0.113.10 /api/test/public -H "$bearer")"
expect "the application service itself, /v3/api-docs with a token" '401|403|404' \
  "$(request -H "$bearer" "http://127.0.0.1:$APP_PORT/v3/api-docs")"
expect "the application service itself, /swagger-ui/index.html" '401|403|404' \
  "$(request "http://127.0.0.1:$APP_PORT/swagger-ui/index.html")"
# only_loopback <port>: something listens on it, and on 127.0.0.1 only
only_loopback() {
  local port=$1 addresses
  addresses=$(ss -ltnH "sport = :$port" |
    awk '{sub(/:[0-9]+$/, "", $4); gsub(/^\[::ffff:|\]$/, "", $4); print $4}' | sort -u)
  [[ "$addresses" == 127.0.0.1 ]]
}
for port in "$APP_PORT" "$AUTH_PORT" "$ALERTING_PORT" "$DB_PORT" "$OTLP_PORT"; do
  check "port $port listens on 127.0.0.1 only" only_loopback "$port"
done

# ----------------------------------------------------------------------------
echo "== the limit of failed logins is per visitor"
attempt() {
  local visitor=$1
  through "$visitor" /api/auth/login -H "$(json)" -d "$(jq -nc --arg id "nobody-$RANDOM$RANDOM@example.com" \
    '{identifier: $id, password: "Wrong-Password-1"}')" >/dev/null
}
for _ in 1 2 3 4 5; do attempt 198.51.100.7; done
through 198.51.100.7 /api/auth/login -H "$(json)" -d "$credentials" >/dev/null
check "five failures block the address they came from" grep -q 'Too many failed' "$WORK/body"
through '192.0.2.99, 198.51.100.7' /api/auth/login -H "$(json)" -d "$credentials" >/dev/null
check "an address the visitor puts in X-Forwarded-For does not escape it" grep -q 'Too many failed' "$WORK/body"
through 198.51.100.7 /api/auth/login -H "$(json)" -H 'Forwarded: for=192.0.2.99' -d "$credentials" >/dev/null
check "neither does the Forwarded header" grep -q 'Too many failed' "$WORK/body"
expect "another visitor signs in" 200 "$(through 203.0.113.20 /api/auth/login -H "$(json)" -d "$credentials")"

# ----------------------------------------------------------------------------
echo "== alerting service"
alerting="http://127.0.0.1:$ALERTING_PORT/api/alertas"
expect "GET /api/alertas without a token" 401 "$(request "$alerting")"
expect "with the token of the authorization service" 200 "$(request -H "$bearer" "$alerting")"

# ----------------------------------------------------------------------------
echo "== a movement goes through SNS and SQS to the alerting service"
# sql <user> <parameter with its password> <database> <statement>, over TCP, where the server asks for the password
sql() {
  local role=$1 secret=$2 database=$3 statement=$4
  compose exec -T -e PGPASSWORD="$(value "$secret")" db \
    psql -h db -U "$role" -d "$database" -v ON_ERROR_STOP=1 -tAc "$statement" >"$WORK/sql.out" 2>&1
}
# Enough to know whether a role gets in
ANY_STATEMENT='SELECT 1'
# No account of the demo writes, so this one becomes USER in the database
check "the account becomes USER" sql vortex_auth VORTEX_AUTH_DB_PASSWORD vortex_auth \
  "INSERT INTO auth.user_roles (user_id, role_id) SELECT u.id, r.id FROM auth.users u, auth.roles r
   WHERE u.username = '$user' AND r.name = 'USER' ON CONFLICT DO NOTHING"
# move <ENTRADA|SAIDA>: one unit of product 1, whose balance in the seed is 10, the minimum
move() {
  local kind=$1
  through 203.0.113.30 /api/movimentos -H "$bearer" -H "$(json)" -H 'Origin: https://caiocv.dev' \
    -d "$(jq -nc --arg t "$kind" '{tipoMovimentacao: $t, quantidadeMovimentada: 1, valorVenda: 2000, produtoId: 1}')"
}
expect "POST /api/movimentos, from caiocv.dev" 201 "$(move SAIDA)"
# processed <n>: within 30 s the alerting service has n movements
processed() {
  local expected=$1
  for _ in {1..30}; do
    sql vortex_alertas ALERTING_DB_PASSWORD vortex_alertas 'SELECT count(*) FROM movimento_processado'
    [[ "$(<"$WORK/sql.out")" == "$expected" ]] && return
    sleep 1
  done
  return 1
}
check "the alerting service processes it" processed 1
request -H "$bearer" "$alerting" >/dev/null
check "and stores an alert of low stock" test "$(jq -c 'map([.produtoId, .estoqueAtual])' "$WORK/body")" = '[[1,9]]'

# ----------------------------------------------------------------------------
echo "== memory"
memory_table() {
  local service id path limit
  printf '  %-9s %7s %7s %7s %7s %7s\n' MiB limit "in use" anon swap peak
  for service in app auth alerting db otelcol gateway; do
    id=$(compose ps -q "$service")
    for path in "/sys/fs/cgroup/docker/$id" "/sys/fs/cgroup/system.slice/docker-$id.scope"; do
      [[ -d "$path" ]] && break
    done
    limit=$(<"$path/memory.max")
    # In use as docker stats counts it: without the inactive page cache, which the kernel takes back when it needs
    awk -v s="$service" -v limit="$limit" -v current="$(<"$path/memory.current")" -v peak="$(<"$path/memory.peak")" \
      -v swap="$(cat "$path/memory.swap.current" 2>/dev/null || echo 0)" '
      $1 == "anon" { anon = $2 } $1 == "inactive_file" { inactive = $2 }
      END { m = 1048576; printf "  %-9s %7d %7d %7d %7d %7d\n", s, limit/m, (current-inactive)/m, anon/m, swap/m, peak/m }
    ' "$path/memory.stat"
  done | awk '{ print; for (i = 2; i <= 6; i++) t[i] += $i }
    END { printf "  %-9s %7d %7d %7d %7d %7d\n", "total", t[2], t[3], t[4], t[5], t[6] }'
}
echo "  at rest:"
memory_table
# Reads through the whole path: gateway, application service, authorization service (validate-token) and database
load() {
  local i paths=(/api/produtos /api/movimentos /api/tipos-produto /api/relatorios/lucro-por-produto
    /api/relatorios/produtos-por-tipo?tipoProdutoId=1 '/api/movimentos?tipo=SAIDA&size=100')
  for ((i = 0; i < REQUESTS; i++)); do
    printf 'url = "%s%s"\noutput = /dev/null\n' "$GATEWAY" "${paths[i % ${#paths[@]}]}"
  done | curl -s --parallel --parallel-max 8 -m 300 -K - -w '%{http_code}\n' -H "X-Origin-Verify: $SECRET" \
    -H 'X-Forwarded-For: 203.0.113.30' -H "$bearer" | sort | uniq -c | tr -s ' \n' ' '
}
answers=$(load)
echo "  $REQUESTS reads, 8 at a time (count and status):$answers"
# One at a time: simultaneous sign-ins of one account can deadlock in the authorization service, and one gets a 500
for _ in {1..20}; do
  through 203.0.113.30 /api/auth/login -H "$(json)" -d "$credentials"
  echo
done >"$WORK/logins.out"
echo "  20 sign-ins, one at a time (count and status):$(sort "$WORK/logins.out" | uniq -c | tr -s ' \n' ' ')"
# One unit in, one unit out, so every second one crosses the minimum again
moves=$((REQUESTS / 10))
for ((i = 0; i < moves; i++)); do
  if ((i % 2)); then move SAIDA; else move ENTRADA; fi
  echo
done >"$WORK/moves.out"
echo "  $moves movements, one at a time (count and status):$(sort "$WORK/moves.out" | uniq -c | tr -s ' \n' ' ')"
check "the alerting service processed them all" processed $((moves + 1))
echo "  after them:"
memory_table
check "every read and sign-in answered 200, and every movement 201" \
  test "$answers" = " $REQUESTS 200 " -a "$(sort -u "$WORK/logins.out" "$WORK/moves.out" | xargs)" = '200 201'

# ----------------------------------------------------------------------------
# After the memory tables, not before: the query below that fills 64 MB of temporary files leaves some 30 MiB of db in swap
# for the rest of the run. The table at the end of this section shows it
echo "== databases"
sql_fails() {
  local message=$1
  shift
  ! sql "$@" && grep -q "$message" "$WORK/sql.out"
}
check "turnward uses pgvector in its own database" \
  sql turnward TURNWARD_DB_PASSWORD turnward "SELECT '[1,2,3]'::vector <-> '[1,2,4]'"
check "and cannot connect to the accounts" \
  sql_fails 'permission denied for database' turnward TURNWARD_DB_PASSWORD vortex_auth "$ANY_STATEMENT"
check "the owner of the stock cannot connect to the accounts" \
  sql_fails 'permission denied for database' vortex VORTEX_DB_PASSWORD vortex_auth "$ANY_STATEMENT"
check "vortex_chat_ro connects to the stock" sql vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex "$ANY_STATEMENT"
check "but reads no table by itself" \
  sql_fails 'permission denied for table' vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex 'SELECT * FROM produto'
check "its transactions are read-only" \
  sql_fails 'read-only transaction' vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex 'CREATE TABLE public.x (id int)'
# chat_refused <what> <message> <statement>: with the read-only setting off, which any session may do
chat_refused() {
  local what=$1 message=$2 statement=$3
  check "even with that setting off: no $what" \
    sql_fails "$message" vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex "BEGIN READ WRITE; $statement; COMMIT"
}
chat_refused "table" 'permission denied for schema' 'CREATE TABLE public.x (id int)'
chat_refused "temporary table" 'permission denied to create temporary' 'CREATE TEMP TABLE x (id int)'
chat_refused "large object" 'permission denied for function' "SELECT lo_from_bytea(0, 'x')"
chat_refused "large object, empty" 'permission denied for function' 'SELECT lo_create(0)'
chat_refused "message in the write-ahead log" 'permission denied for function' \
  "SELECT pg_logical_emit_message(false, 'x', 'x')"
chat_refused "notification" 'permission denied for function' "SELECT pg_notify('x', 'x')"
for database in postgres template1; do
  check "and it cannot connect to $database" \
    sql_fails 'permission denied for database' vortex_chat_ro VORTEX_CHAT_DB_PASSWORD "$database" "$ANY_STATEMENT"
done
check "a slow query of its own stops at 2 s" \
  sql_fails 'statement timeout' vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex 'SELECT pg_sleep(5)'
check "without that limit, a large one stops at 64 MB of temporary files" \
  sql_fails 'temp_file_limit' vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex \
  'SET statement_timeout = 0; SELECT count(*) FROM generate_series(1, 10000000)'
check "a wrong password is refused" sql_fails 'password authentication failed' vortex JWT_SECRET vortex "$ANY_STATEMENT"
# chat_has <settings> <database or connection string>: what a new session of vortex_chat_ro starts with
chat_has() {
  local settings=$1 target=$2
  sql vortex_chat_ro VORTEX_CHAT_DB_PASSWORD "$target" "SELECT concat_ws(' ', current_setting('statement_timeout'),
    current_setting('default_transaction_read_only'), current_setting('temp_file_limit'))" &&
    [[ "$(<"$WORK/sql.out")" == "$settings" ]]
}
# PostgreSQL has no privilege against this: every role may change its own settings and password, for good
undo_settings() {
  sql vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex "BEGIN READ WRITE; ALTER ROLE vortex_chat_ro RESET ALL;
    ALTER ROLE vortex_chat_ro IN DATABASE vortex SET default_transaction_read_only = off; COMMIT" &&
    chat_has '0 off 64MB' vortex
}
check "vortex_chat_ro can undo two of its settings for every later session, but not the 64 MB" undo_settings
check "a client that sends both when it connects has them all the same" \
  chat_has '2s on 64MB' "dbname=vortex options='-c default_transaction_read_only=on -c statement_timeout=2s'"
change_password() {
  sql vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex \
    "BEGIN READ WRITE; ALTER ROLE vortex_chat_ro PASSWORD 'another'; COMMIT" &&
    sql_fails 'password authentication failed' vortex_chat_ro VORTEX_CHAT_DB_PASSWORD vortex "$ANY_STATEMENT"
}
check "it can also change its password, which locks the chat out" change_password
check "the init script runs again on the database in use" \
  compose exec -T db /docker-entrypoint-initdb.d/10-databases.sh
check "and gives it the settings and the password back" chat_has '2s on 64MB' vortex
expect "and the application service keeps working" 200 "$(through 203.0.113.10 /api/produtos -H "$bearer")"
echo "  db after the query of 64 MB:"
memory_table | awk 'NR == 1 || $1 == "db"'
survived() {
  [[ "$(compose ps -q | xargs docker inspect -f '{{.RestartCount}} {{.State.OOMKilled}}' | sort -u)" == "0 false" ]]
}
check "no container restarted or ran out of memory" survived

# ----------------------------------------------------------------------------
echo "== telemetry and logs"
collector=$(docker inspect -f '{{range .NetworkSettings.Networks}}{{.IPAddress}}{{end}}' "$(compose ps -q otelcol)")
accepted() {
  local signal=$1
  curl -s -m 5 "$collector:8888/metrics" | grep -E "^otelcol_receiver_accepted_$signal" | grep -qv ' 0$'
}
for signal in spans metric_points log_records; do
  check "the collector received $signal" accepted "$signal"
done
# The refresh token of the start was exchanged minutes ago. Used again, it ends the session and leaves a line in the log
# of the authorization service, which carries the id of the trace
trace_id=$(openssl rand -hex 16)
expect "a refresh token used twice" 401 "$(through 203.0.113.10 /api/auth/refresh -H "$(json)" \
  -H 'Origin: https://caiocv.dev' -H "traceparent: 00-$trace_id-$(openssl rand -hex 8)-01" \
  -d "$(jq -nc --arg t "$refresh" '{refreshToken: $t}')")"
marker="marker$(openssl rand -hex 8)"
through 203.0.113.10 "/api/produtos?q=$marker" -H "$bearer" >/dev/null
compose stop --timeout 5 app >/dev/null 2>&1
expect "with the application service down" 502 "$(through 203.0.113.10 "/api/produtos?q=$marker" -H "$bearer")"
compose logs --no-color --no-log-prefix gateway >"$WORK/gateway.log" 2>&1
check "the gateway logs the path, the visitor and the status" \
  grep -q '"remote_addr":"203.0.113.10","method":"GET","path":"/api/produtos","status":502' "$WORK/gateway.log"
refute "and never the query string" grep -q "$marker" "$WORK/gateway.log"
compose logs --no-color >"$WORK/all.log" 2>&1
reuse_is_traced() { grep 'Rotated refresh token used again' "$WORK/all.log" | grep -qE '"traceId":"[0-9a-f]{32}"'; }
check "the authorization service logs it, with the id of a trace" reuse_is_traced
refute "which is not the one the visitor sent" grep -q "$trace_id" "$WORK/all.log"
# "<name> <line>" for each secret, as Parameter Store has it and as .env hands it to the containers: the collector gets
# the Grafana Cloud token only inside GRAFANA_CLOUD_BASIC_AUTH, in base64
secrets() {
  local file
  for file in "$WORK"/parameters/*; do
    awk -v name="${file##*/}" '!/^-----/ { print name, $0 }' "$file"
  done
  sed -n "s/^\([A-Z_]*\)='\(.*\)'$/\1 \2/p" "$WORK/cloud/.env"
}
# Not secrets: a name of a resource, an address and a number
secrets | grep -vE '^(VORTEX_SNS_TOPICO_EVENTOS|GRAFANA_CLOUD_(OTLP_ENDPOINT|INSTANCE_ID)) ' >"$WORK/secrets"
no_secret_in_logs() {
  local name line status=0
  while read -r name line; do
    if grep -qF -- "$line" "$WORK/all.log"; then
      echo "      $name is in a log"
      status=1
    fi
  done <"$WORK/secrets"
  return $status
}
check "the list of secrets has the header of the collector" grep -q '^GRAFANA_CLOUD_BASIC_AUTH .' "$WORK/secrets"
check "no password, token or key in any log ($(wc -l <"$WORK/all.log") lines)" no_secret_in_logs
refute "no access or refresh token either" grep -qF -e "$token" -e "$refresh" "$WORK/all.log"

echo
echo "$PASS passed, $FAIL failed"
[[ $FAIL -eq 0 ]]
