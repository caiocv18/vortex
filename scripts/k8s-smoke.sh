#!/usr/bin/env bash
# Installs charts/vortex in a throwaway kind cluster and proves the light mode works there: the five pods ready, the
# health checks, a sign-up, a login and the product list behind its token. The cluster is always deleted at the end.
#
#   ./scripts/k8s-smoke.sh                        the whole proof
#   ./scripts/k8s-smoke.sh --without-jwt-secret   leaves the RSA key pair out: the run has to fail and name the pods
#
# WAIT_TIMEOUT (default 5m) is how long the installation may take to become ready.
# Needs docker 28 or later, kind, helm 4, kubectl, openssl, curl and jq, the ports of the light mode free and about 2 GB
# of memory. It uses a kubeconfig of its own, so the clusters you already have are neither read nor changed.
set -euo pipefail

repo_dir=$(cd "$(dirname "$0")/.." && pwd)
chart="$repo_dir/charts/vortex"
# The launcher removes every container with "vortex" in its name, and kind names the node after the cluster
cluster="chart-smoke"
node="$cluster-control-plane"
# The default node of kind v0.33.0, with the digest of its release notes. kubectl has to be of the same version
node_image=kindest/node:v1.37.0@sha256:a1ed56cfb0e7b93589bdf97c8cd566405a265939e3620fc4f5de89adff580ae5
namespace=vortex
wait_timeout=${WAIT_TIMEOUT:-5m}
jwt_secret=vortex-jwt
database_secret=vortex-auth-db
helm_values=(--set "secrets.jwt=$jwt_secret" --set "secrets.database=$database_secret")
with_jwt_secret=true

work=""
cluster_started=false
creating=""
# kind creates a Docker network called "kind" and never removes it
network_existed=false
forwards=()

die() {
  echo "k8s-smoke: $*" >&2
  exit 1
}

step() {
  printf 'k8s-smoke [%3ds] %s\n' "$SECONDS" "$*"
}

node_exists() {
  [[ -n "$(docker ps --all --quiet --filter "name=^$node\$")" ]]
}

# A run killed with -9 cleans nothing up. Its folder holds the private key and the passwords, so it is named here too
refuse_existing_cluster() {
  if node_exists; then
    die "a cluster named $cluster already exists. If no other run is using it, delete what was left:
  kind delete cluster --name $cluster
  rm -r ${TMPDIR:-/tmp}/k8s-smoke.*"
  fi
}

# Nothing may stop it halfway: not a second signal, and not an output nobody reads any more (a closed terminal, or a
# "| tee" that the same Ctrl+C killed), which makes every message below fail
cleanup() {
  local rc=$?
  trap - EXIT
  trap '' HUP INT QUIT PIPE TERM
  set +e
  [[ ${#forwards[@]} -eq 0 ]] || kill "${forwards[@]}" 2> /dev/null
  if [[ -n "$creating" ]]; then
    step "interrupted; waiting for kind to finish, so that nothing is left behind"
    wait "$creating"
  fi
  if $cluster_started; then
    step "deleting the cluster"
    kind delete cluster --name "$cluster" > "$work/kind.log" 2>&1
    if node_exists; then
      echo "k8s-smoke: the cluster is still there; run: kind delete cluster --name $cluster" >&2
      cat "$work/kind.log" >&2
      rc=1
    fi
    $network_existed || docker network rm kind > /dev/null 2>&1
  fi
  [[ -z "$work" ]] || rm -rf "$work"
  if [[ $rc -eq 0 ]]; then step "passed"; else step "FAILED"; fi
  exit "$rc"
}

# Names the pods that are not ready, then says why: the warnings Kubernetes recorded and the end of each log
report_unready() {
  local pods pod
  kubectl get pods >&2 || return 0
  pods=$(kubectl get pods --output json | jq -r \
    '.items[] | select(any(.status.conditions[]?; .type == "Ready" and .status == "True") | not) | .metadata.name')
  for pod in $pods; do
    echo "k8s-smoke: pod $pod did not become ready" >&2
  done
  kubectl get events --field-selector type=Warning --output json |
    jq -r '.items[] | "  \(.involvedObject.kind) \(.involvedObject.name): \(.reason): \(.message | gsub("\\s+"; " "))"' | sort -u >&2
  for pod in $pods; do
    kubectl logs "$pod" --tail 20 --prefix >&2 2> /dev/null || true
  done
}

check_chart() {
  local name output
  helm lint --strict --quiet "$chart" "${helm_values[@]}"
  for name in jwt database; do
    if output=$(helm template vortex "$chart" "${helm_values[@]}" --set "secrets.$name=" 2>&1); then
      die "the chart rendered without secrets.$name"
    fi
    [[ "$output" == *"secrets.$name is missing"* ]] || die "without secrets.$name the chart stops for another reason: $output"
  done
}

# Fills the array images with what the rendered chart runs; the front ends are built here, one at a time
prepare_images() {
  local image
  mapfile -t images < <(helm template vortex "$chart" "${helm_values[@]}" | sed -n 's/^ *image: *//p' | sort -u)
  for image in "${images[@]}"; do
    case "$image" in
      vortex-front-app:*) docker build --quiet --tag "$image" "$repo_dir/frontend/vortex-application-service" ;;
      vortex-front-auth:*) docker build --quiet --tag "$image" "$repo_dir/frontend/vortex-authorization-service" ;;
      *) docker image inspect "$image" > /dev/null 2>&1 || docker pull --quiet "$image" ;;
    esac
  done
}

# Not "kind load docker-image": with Docker's containerd image store it asks for every platform of the image, and only
# one was pulled (kind's known issues page)
load_images() {
  local image platform
  platform=$(docker version --format '{{.Server.Os}}/{{.Server.Arch}}')
  for image in "${images[@]}"; do
    docker image save --platform "$platform" --output "$work/image.tar" "$image"
    kind load image-archive "$work/image.tar" --name "$cluster"
    rm "$work/image.tar"
  done
}

create_secrets() {
  openssl genpkey -quiet -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$work/privateKey.pem"
  openssl pkey -in "$work/privateKey.pem" -pubout -out "$work/publicKey.pem"
  openssl rand -hex 24 | tr -d '\n' > "$work/password"
  kubectl create secret generic "$database_secret" --from-file "$work/password"
  if $with_jwt_secret; then
    kubectl create secret generic "$jwt_secret" --from-file "$work/privateKey.pem" --from-file "$work/publicKey.pem"
  else
    step "leaving out the Secret $jwt_secret, as asked: this run has to fail"
  fi
}

# An answer only counts once kubectl says it holds the port: the ports were checked minutes ago, and another program may
# have taken this one since. Only the IPv4 address, because given both kubectl goes on when it gets just one
forward() {
  local service=$1 port=$2 i
  local log="$work/forward-$service.log"
  kubectl port-forward --address 127.0.0.1 "svc/$service" "$port:$port" > "$log" 2>&1 &
  forwards+=("$!")
  for ((i = 0; i < 30; i++)); do
    kill -0 "${forwards[-1]}" 2> /dev/null || break
    if grep -q '^Forwarding from' "$log" && curl -s --output /dev/null --max-time 2 "http://127.0.0.1:$port/"; then return 0; fi
    sleep 1
  done
  die "port $port does not reach $service; kubectl said: $(cat "$log")"
}

# expect <status> <what is being checked> <curl arguments>: the body stays in $work/body
expect() {
  local wanted=$1 label=$2 got
  shift 2
  got=$(curl -sS --output "$work/body" --write-out '%{http_code}' --max-time 30 "$@") || true
  [[ "$got" == "$wanted" ]] || die "$label: got $got, wanted $wanted: $(head -c 500 "$work/body")"
  echo "  $label: $got"
}

# expect_products <what is being checked> <url>: the status alone would not do, because the nginx of the main front end
# answers 200 with the page to any path it does not know
expect_products() {
  local label=$1 url=$2
  expect 200 "$label" --header "@$work/authorization" "$url"
  jq --exit-status '.page.totalElements > 0' "$work/body" > /dev/null 2>&1 ||
    die "$label: the answer is not a list with products: $(head -c 200 "$work/body")"
}

prove_api() {
  local token
  # jq reads the user from the environment: an --arg would show the password in the process list
  SMOKE_USER="smoke-$(openssl rand -hex 4)"
  SMOKE_PASSWORD="$(openssl rand -hex 16)Aa1!"
  export SMOKE_USER SMOKE_PASSWORD

  expect 200 "GET :8080/health" http://127.0.0.1:8080/health
  expect 200 "GET :8081/q/health" http://127.0.0.1:8081/q/health
  expect 200 "GET :5173/" http://127.0.0.1:5173/
  expect 200 "GET :3001/" http://127.0.0.1:3001/
  jq -n '{email: (env.SMOKE_USER + "@example.com"), username: env.SMOKE_USER,
      password: env.SMOKE_PASSWORD, confirmPassword: env.SMOKE_PASSWORD}' > "$work/register.json"
  expect 201 "POST :8081/api/auth/register" --json "@$work/register.json" http://127.0.0.1:8081/api/auth/register
  jq -n '{identifier: env.SMOKE_USER, password: env.SMOKE_PASSWORD}' > "$work/login.json"
  expect 200 "POST :8081/api/auth/login" --json "@$work/login.json" http://127.0.0.1:8081/api/auth/login
  token=$(jq -r '.data.accessToken // empty' "$work/body")
  [[ -n "$token" ]] || die "the login answered without an access token"
  printf 'Authorization: Bearer %s\n' "$token" > "$work/authorization"

  expect 401 "GET :8080/api/produtos without a token" http://127.0.0.1:8080/api/produtos
  expect_products "GET :8080/api/produtos" http://127.0.0.1:8080/api/produtos
  # The nginx of the main front end reaches the application by the name of its Service
  expect_products "GET :5173/api/produtos" http://127.0.0.1:5173/api/produtos
}

# expect_database <open|closed> <deployment>: whether PostgreSQL's port answers one of its pods. The answer is a word said
# inside the pod, so that a kubectl or a DNS that failed is never taken for a refused connection
expect_database() {
  local wanted=$1 deployment=$2 got
  got=$(kubectl exec "deploy/$deployment" -- sh -c '
    if ! command -v nc > /dev/null; then echo "no nc in the image"
    elif ! getent hosts vortex-auth-db > /dev/null; then echo "no address for vortex-auth-db"
    elif nc -z -w 5 vortex-auth-db 5432; then echo open
    else echo closed; fi') || got="kubectl exec failed"
  [[ "$got" == "$wanted" ]] || die "PostgreSQL's port from $deployment: $got, wanted $wanted"
  echo "  PostgreSQL's port from $deployment: $got"
}

# The authorization service comes first: it proves the port answers when the NetworkPolicy lets the pod in
prove_network_policy() {
  expect_database open vortex-auth
  expect_database closed vortex-app
  expect_database closed vortex-front-app
  expect_database closed vortex-front-auth
}

report_memory() {
  echo "  node: $(docker stats --no-stream --format '{{.MemUsage}}' "$node")"
  docker exec "$node" crictl stats --output json |
    jq -r --arg namespace "$namespace" '.stats[] | select(.attributes.labels["io.kubernetes.pod.namespace"] == $namespace)
      | "  \(.attributes.labels["io.kubernetes.pod.name"]): \((.memory.workingSetBytes.value | tonumber) / 1048576 | round) MiB"'
}

case "${1:-}" in
  "") ;;
  --without-jwt-secret) with_jwt_secret=false ;;
  *) die "usage: k8s-smoke.sh [--without-jwt-secret]" ;;
esac

for tool in docker kind helm kubectl openssl curl jq ss setsid; do
  command -v "$tool" > /dev/null || die "$tool not found"
done
# Before the ports, which a run that was killed may still hold
refuse_existing_cluster
for port in 8080 8081 5173 3001; do
  [[ -z "$(ss -ltnH "sport = :$port")" ]] || die "port $port is in use; stop what listens on it first"
done

trap cleanup EXIT
# 128 plus the number of the signal, as the shell would report it
trap 'exit 129' HUP
trap 'exit 130' INT
trap 'exit 131' QUIT
trap 'exit 141' PIPE
trap 'exit 143' TERM
# Only this user can enter the folder, which holds the key pair and the passwords of the run
work=$(mktemp -d "${TMPDIR:-/tmp}/k8s-smoke.XXXXXX")
export KUBECONFIG="$work/kubeconfig" KUBECACHEDIR="$work/kube-cache"

step "checking the chart"
check_chart
step "preparing the images"
images=()
prepare_images
step "creating the cluster"
if docker network inspect kind > /dev/null 2>&1; then network_existed=true; fi
# Again: the images may have taken minutes, and from the next line on the cleanup deletes the cluster of this name
refuse_existing_cluster
cluster_started=true
# In a session of its own, out of reach of a Ctrl+C: when kind dies halfway, Docker still finishes the node it was asked
# for, and that node appears after the cleanup
setsid kind create cluster --name "$cluster" --image "$node_image" --wait 2m > "$work/kind.log" 2>&1 &
creating=$!
kind_status=0
wait "$creating" || kind_status=$?
creating=""
[[ $kind_status -eq 0 ]] || die "kind did not create the cluster: $(cat "$work/kind.log")"
step "loading ${#images[@]} images"
load_images

# The namespace refuses any pod that would run as root or with a privilege it does not need
kubectl create namespace "$namespace"
kubectl label namespace "$namespace" pod-security.kubernetes.io/enforce=restricted
kubectl config set-context --current --namespace "$namespace"
create_secrets

step "installing the chart"
if ! helm install vortex "$chart" --namespace "$namespace" "${helm_values[@]}" --wait --timeout "$wait_timeout" > "$work/install.log" 2>&1; then
  tail -n 5 "$work/install.log" >&2
  report_unready
  die "the chart did not become ready in $wait_timeout"
fi
kubectl get pods

step "forwarding the ports"
forward vortex-app 8080
forward vortex-auth 8081
forward vortex-front-app 5173
forward vortex-front-auth 3001
step "calling the services"
prove_api
prove_network_policy
step "memory in use"
report_memory
