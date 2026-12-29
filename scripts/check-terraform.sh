#!/usr/bin/env bash
# The checks of infra/terraform, the same in the workflow (.github/workflows/terraform.yml) and by hand.
#
#   ./scripts/check-terraform.sh                    every check, in the order below
#   ./scripts/check-terraform.sh lint checkov       only the ones named
#   ./scripts/check-terraform.sh install <folder>   the pinned tools in <folder>, to put in PATH, and the tflint
#                                                   rulesets where tflint looks for them (Linux x86_64 only)
#
#   fmt        terraform fmt, without changing a file
#   validate   terraform init, with the lock file read-only, and validate in each root module
#   test       terraform test in each root module that has tests, against mocked providers
#   lint       tflint with the AWS and Google rulesets (infra/terraform/.tflint.hcl)
#   checkov    misconfigurations; an exception is a "#checkov:skip=<id>:<reason>" inside the resource
#
# It never plans or applies, and no cloud session of the machine is within its reach.
set -euo pipefail

# The tools the workflow installs. Dependabot does not see them. To bump one, take a release at least a week old, check
# its signature and write the new version and SHA-256 here:
#   terraform  gpgv on terraform_<version>_SHA256SUMS.sig, with the key of https://www.hashicorp.com/.well-known/pgp-key.txt
#   tflint and its rulesets  gh attestation verify checksums.txt --repo terraform-linters/<repository>. A ruleset's version
#              is in .tflint.hcl too: when the two differ, tflint does not find the plugin and the check fails
#   checkov    no signature to check, only the digest that GitHub shows for the asset. Not every release has the Linux
#              binary: 3.4.5 does, 3.4.6 to 3.4.20 do not
TERRAFORM_VERSION=1.17.3
TERRAFORM_SHA256=c020da3e2b9e6ab1484119034bfe4233aa2b1669fc10e2455edded020ccd0510
TFLINT_VERSION=0.66.0
TFLINT_SHA256=22be11cadc25cd02401e94c0ccc91aa63467debb8485c2a755d98f4c0a9d1e2e
TFLINT_AWS_VERSION=0.50.0
TFLINT_AWS_SHA256=cdd433fdbc0929e7b9f9709dd9e72237fdfe1fc235674445c284b1e4b94a5c26
TFLINT_GOOGLE_VERSION=0.41.0
TFLINT_GOOGLE_SHA256=efb3910bbc9f0b90bebd76d475ca6cd2cf04a032f6cddc8fa7a334e5011da6d6
CHECKOV_VERSION=3.4.5
CHECKOV_SHA256=8b088b4b7c0ffffa47c5c463978057187c457b62ccdcc2137697d5b3be3de79e

all_checks=(fmt validate test lint checkov)
github=https://github.com
linters=$github/terraform-linters

repo_dir=$(cd "$(dirname "$0")/.." && pwd)
stacks="$repo_dir/infra/terraform"
# Turns on what the stacks leave off by default: both scanners skip a resource whose count is zero
scan_vars="$stacks/scan.tfvars"

# No check needs an account. A session of whoever runs this stays out of reach, so a test that lost its mock fails here
# as it does in the workflow, instead of reading the real account
unset AWS_PROFILE AWS_SESSION_TOKEN GOOGLE_CREDENTIALS GOOGLE_CLOUD_KEYFILE_JSON GCLOUD_KEYFILE_JSON GOOGLE_OAUTH_ACCESS_TOKEN
export AWS_CONFIG_FILE=/dev/null AWS_SHARED_CREDENTIALS_FILE=/dev/null AWS_EC2_METADATA_DISABLED=true
export AWS_ACCESS_KEY_ID=none AWS_SECRET_ACCESS_KEY=none
export GOOGLE_APPLICATION_CREDENTIALS=/dev/null CLOUDSDK_CONFIG=/nonexistent
# No call home to ask for a newer version
export CHECKPOINT_DISABLE=true
# Without it checkov passes over a file that it cannot parse, says nothing with --quiet and ends green
export CKV_PARSE_ERROR_FAIL=true
# One copy of each provider for the five root modules: the AWS one alone takes hundreds of megabytes
export TF_PLUGIN_CACHE_DIR=${TF_PLUGIN_CACHE_DIR:-$HOME/.terraform.d/plugin-cache}
# Every terraform command complains when the folder is missing, fmt included
mkdir -p "$TF_PLUGIN_CACHE_DIR"

die() {
  echo "check-terraform: $*" >&2
  exit 1
}

step() {
  printf '\n== %s\n' "$*"
}

need() {
  local tool=$1
  command -v "$tool" > /dev/null || die "$tool is not in PATH. $0 install <folder> downloads the pinned one"
}

# --- install ---------------------------------------------------------------------------------------------------------

download() {
  local url=$1 sha256=$2 file=$3
  # HTTPS only, redirects included (GitHub redirects release downloads to another host)
  curl --proto '=https' --tlsv1.2 -fsSL --retry 3 -o "$file" "$url"
  echo "$sha256  $file" | sha256sum -c -
}

# The release asset itself, not tflint --init: that one asks GitHub's API where the asset is, and without a token the
# API allows 60 calls an hour per address, which the runners share
install_ruleset() {
  local name=$1 version=$2 sha256=$3 archives=$4
  local repository=tflint-ruleset-$name
  local archive=$archives/$repository.zip
  local folder=${TFLINT_PLUGIN_DIR:-$HOME/.tflint.d/plugins}/github.com/terraform-linters/$repository/$version
  download "$linters/$repository/releases/download/v$version/${repository}_linux_amd64.zip" "$sha256" "$archive"
  mkdir -p "$folder"
  unzip -oq "$archive" "$repository" -d "$folder"
}

install_tools() {
  local folder=$1 archives
  [[ "$(uname -sm)" == "Linux x86_64" ]] || die "the pinned binaries are for Linux x86_64, and this is $(uname -sm)"
  mkdir -p "$folder"
  archives=$(mktemp -d)
  # shellcheck disable=SC2064 # expanded now on purpose: the variable is gone when the trap runs
  trap "rm -r '$archives'" EXIT

  download "https://releases.hashicorp.com/terraform/$TERRAFORM_VERSION/terraform_${TERRAFORM_VERSION}_linux_amd64.zip" \
    "$TERRAFORM_SHA256" "$archives/terraform.zip"
  unzip -oq "$archives/terraform.zip" terraform -d "$folder"

  download "$linters/tflint/releases/download/v$TFLINT_VERSION/tflint_linux_amd64.zip" "$TFLINT_SHA256" "$archives/tflint.zip"
  unzip -oq "$archives/tflint.zip" tflint -d "$folder"
  install_ruleset aws "$TFLINT_AWS_VERSION" "$TFLINT_AWS_SHA256" "$archives"
  install_ruleset google "$TFLINT_GOOGLE_VERSION" "$TFLINT_GOOGLE_SHA256" "$archives"

  # The binary, not the Python package, which brings about a hundred others to pin
  download "$github/bridgecrewio/checkov/releases/download/$CHECKOV_VERSION/checkov_linux_X86_64.zip" \
    "$CHECKOV_SHA256" "$archives/checkov.zip"
  unzip -ojq "$archives/checkov.zip" dist/checkov -d "$folder"
}

# --- checks ----------------------------------------------------------------------------------------------------------

# A root module is a folder with a backend of its own, so a new stack is checked without a change here
find_roots() {
  mapfile -t roots < <(cd "$stacks" && find . -name .terraform -prune -o -name backend.tf -printf '%P\n' | sed 's|/backend.tf$||' | sort)
  [[ ${#roots[@]} -gt 0 ]] || die "no root module found in $stacks"
}

# Its own data folder, inside the git-ignored .terraform: a stack that someone initialized against the real backend
# keeps its state settings and its providers
terraform_in() {
  local root=$1
  shift
  TF_DATA_DIR="$stacks/$root/.terraform/check" terraform -chdir="$stacks/$root" "$@"
}

# Once per run: validate and test share it, and checking the hash of a provider this size takes seconds
declare -A initialized=()
init_root() {
  local root=$1
  [[ -z "${initialized[$root]:-}" ]] || return 0
  terraform_in "$root" init -backend=false -input=false -lockfile=readonly || return 1
  initialized[$root]=yes
}

check_fmt() {
  need terraform
  terraform fmt -check -recursive -diff "$stacks"
}

check_validate() {
  local root status=0
  need terraform
  for root in "${roots[@]}"; do
    step "validate $root"
    { init_root "$root" && terraform_in "$root" validate; } || status=1
  done
  return "$status"
}

check_test() {
  local root status=0
  need terraform
  for root in "${roots[@]}"; do
    [[ -d "$stacks/$root/tests" ]] || continue
    step "test $root"
    { init_root "$root" && terraform_in "$root" test; } || status=1
  done
  return "$status"
}

# A variable renamed in a stack and not in scan.tfvars would turn its resources off again, and every scan would pass
check_scan_vars() {
  local name
  while read -r name; do
    grep -rq --include='*.tf' "^variable \"$name\" " "$stacks" || die "scan.tfvars sets $name, which no stack declares"
  done < <(sed -nE 's/^([a-z_0-9]+) *=.*/\1/p' "$scan_vars")
}

check_lint() {
  need tflint
  check_scan_vars
  # --recursive takes no --chdir
  (cd "$stacks" && tflint --recursive --config="$stacks/.tflint.hcl" --var-file="$scan_vars")
}

check_checkov() {
  need checkov
  check_scan_vars
  # --skip-download: only the checks inside the binary, no call to the vendor's API
  checkov --directory "$stacks" --framework terraform --var-file "$scan_vars" --skip-download --compact --quiet
}

main() {
  local first=${1:-} folder=${2:-} check failed=()
  if [[ "$first" == install ]]; then
    [[ $# -eq 2 ]] || die "usage: $0 install <folder>"
    install_tools "$folder"
    return
  fi
  [[ $# -gt 0 ]] || set -- "${all_checks[@]}"
  for check in "$@"; do
    case "$check" in
      fmt | validate | test | lint | checkov) ;;
      *) die "unknown check: $check. The checks are: ${all_checks[*]}" ;;
    esac
  done

  find_roots
  # Each one runs even after another failed, so a single run shows everything there is to fix
  for check in "$@"; do
    step "$check"
    "check_$check" || failed+=("$check")
  done
  [[ ${#failed[@]} -eq 0 ]] || die "failed: ${failed[*]}"
  printf '\ncheck-terraform: %s passed\n' "$*"
}

main "$@"
