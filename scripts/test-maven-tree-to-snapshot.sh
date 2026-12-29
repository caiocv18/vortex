#!/bin/bash
# Tests of maven-tree-to-snapshot.sh over the small tree in fixtures/maven-tree.json, which has what the real
# trees have (direct, indirect, test, classifier) and what they may bring one day (the same jar in two branches,
# another type, a version with a character that a package URL escapes). No Maven, no network.
# Usage: bash scripts/test-maven-tree-to-snapshot.sh   (exits 1 when a test fails)

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
CONVERT="$ROOT/scripts/maven-tree-to-snapshot.sh"
TREE="$ROOT/scripts/fixtures/maven-tree.json"
MODULE=backend/vortex-sample-service

# What GitHub Actions sets on a push to master
export GITHUB_SHA=0123456789abcdef0123456789abcdef01234567
export GITHUB_REF=refs/heads/master
export GITHUB_RUN_ID=4242
export GITHUB_SERVER_URL=https://github.com
export GITHUB_REPOSITORY=caiocv18/vortex

PASS=0
FAIL=0
ok() { local desc=$1; PASS=$((PASS + 1)); printf '  ✅ %s\n' "$desc"; }
nok() { local desc=$1; FAIL=$((FAIL + 1)); printf '  ❌ %s\n' "$desc"; }

WORK=$(mktemp -d)
trap 'rm -rf "$WORK"' EXIT

# equals <description> <jq filter over the snapshot> <expected compact JSON>
equals() {
    local desc=$1 filter=$2 expected=$3 got
    got=$(jq -c "$filter" "$WORK/snapshot.json" 2>&1)
    if [[ "$got" == "$expected" ]]; then ok "$desc"; else nok "$desc: expected $expected, got ${got:-nothing}"; fi
}

# dependency <description> <package URL> <relationship> <scope> <package URLs of its children, as a JSON array>
dependency() {
    local desc=$1 url=$2 relationship=$3 scope=$4 children=$5
    equals "$desc" ".manifests[].resolved[\"$url\"]" \
        "{\"package_url\":\"$url\",\"relationship\":\"$relationship\",\"scope\":\"$scope\",\"dependencies\":$children}"
}

# refuses <description> <arguments...>: exits with an error and prints no snapshot, so nothing can be submitted
refuses() {
    local desc=$1 status
    shift
    bash "$CONVERT" "$@" > "$WORK/refused.json" 2> "$WORK/refused.err"
    status=$?
    if [[ "$status" -ne 0 && "$status" -ne 127 && ! -s "$WORK/refused.json" && -s "$WORK/refused.err" ]]; then
        ok "$desc"
    else
        nok "$desc: exit $status, $(wc -c < "$WORK/refused.json") bytes of snapshot"
    fi
}

echo "Conversion of the sample tree"
if bash "$CONVERT" "$MODULE" "$TREE" > "$WORK/snapshot.json"; then ok "converts the tree"; else nok "converts the tree"; fi

echo "Snapshot (the API refuses a key it does not know)"
equals "only the keys of the API" 'keys' '["detector","job","manifests","ref","scanned","sha","version"]'
equals "commit and branch of the run" '[.version, .sha, .ref]' "[0,\"$GITHUB_SHA\",\"$GITHUB_REF\"]"
equals "a correlator that does not change between runs" '.job' \
    "{\"id\":\"4242\",\"correlator\":\"dependency-submission $MODULE\",\"html_url\":\"https://github.com/caiocv18/vortex/actions/runs/4242\"}"
equals "a detector with name, version and URL" '.detector | [.name, (.version | type), (.url | startswith("https://"))]' \
    '["vortex-maven-tree","string",true]'
equals "the time in UTC" '.scanned | test("^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$")' 'true'
equals "one manifest, named and located as the pom" '.manifests | map_values(del(.resolved))' \
    "{\"$MODULE/pom.xml\":{\"name\":\"$MODULE/pom.xml\",\"file\":{\"source_location\":\"$MODULE/pom.xml\"}}}"

echo "Dependencies"
G=pkg:maven/com.example
dependency "a direct dependency lists its children" "$G.web/web-starter@4.2.1" direct runtime \
    "[\"$G.web/embedded-server@11.0.30\",\"$G/json@2.0.0\"]"
dependency "a jar brought by another one is indirect" "$G.web/embedded-server@11.0.30" indirect runtime \
    "[\"$G/annotations@3.0.0\"]"
dependency "indirect in one branch and declared in the pom is direct" "$G/annotations@3.0.0" direct runtime '[]'
dependency "repeated in two branches: one entry, the children of both, and runtime wins over test" \
    "$G/json@2.0.0" indirect runtime "[\"$G/json-assert@2.0.0\",\"$G/json-core@2.0.0\"]"
dependency "test scope is development, direct" "$G/test-starter@4.2.1" direct development \
    "[\"$G/assertions@3.27.0\",\"$G/json@2.0.0\"]"
dependency "test scope is development, indirect" "$G/assertions@3.27.0" indirect development '[]'
dependency "provided scope is runtime" "$G/servlet-api@6.1.0" direct runtime '[]'
dependency "the main jar and its tests are two packages: the main one" "$G/broker@4.4.0" direct runtime \
    "[\"$G/native@1.1.0%2Bbuild.7?classifier=linux-x86_64\"]"
dependency "the main jar and its tests are two packages: the tests" \
    "$G/broker@4.4.0?classifier=tests&type=test-jar" direct development '[]'
dependency "a classifier, and an escaped version" "$G/native@1.1.0%2Bbuild.7?classifier=linux-x86_64" indirect runtime '[]'
equals "every package once, and never the module itself" '.manifests[].resolved | length' '12'

echo "Refusals"
echo '{"groupId":"com.example","artifactId":"shop","version":"0.1.0"}' > "$WORK/no-children.json"
jq 'del(.children[0].version)' "$TREE" > "$WORK/no-version.json"
head -c 400 "$TREE" > "$WORK/cut.json"
: > "$WORK/empty.json"
refuses "a tree without dependencies, which would empty the manifest" "$MODULE" "$WORK/no-children.json"
refuses "a dependency without a version" "$MODULE" "$WORK/no-version.json"
refuses "a file cut in the middle" "$MODULE" "$WORK/cut.json"
refuses "an empty file" "$MODULE" "$WORK/empty.json"
refuses "a file that does not exist" "$MODULE" "$WORK/missing.json"
refuses "a call without the tree" "$MODULE"
GITHUB_SHA='' refuses "a run without the commit" "$MODULE" "$TREE"

echo
echo "$PASS passed, $FAIL failed"
[[ "$FAIL" -eq 0 ]]
