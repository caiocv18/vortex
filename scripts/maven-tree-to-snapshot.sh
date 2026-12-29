#!/bin/bash
# Turns the tree of one Maven module into a snapshot for GitHub's Dependency submission API, which puts the jars
# that a parent or a BOM brings in into the dependency graph (ADR 0005, amendment of 2026-12-28).
#
# Usage: scripts/maven-tree-to-snapshot.sh <module folder> <tree.json> > snapshot.json
#   The folder is relative to the root of the repository (backend/vortex-application-service). The tree comes from
#   mvnw org.apache.maven.plugins:maven-dependency-plugin:<version>:tree -DoutputType=json -DoutputFile=<tree.json>
#
# Needs jq and the variables that GitHub Actions sets. It reads the tree and nothing else, no network: the job
# submit of .github/workflows/dependency-submission.yml sends the result.
# The fields: https://docs.github.com/en/rest/dependency-graph/dependency-submission
set -euo pipefail

if [[ $# -ne 2 ]]; then
  echo "Usage: $0 <module folder> <tree.json>" >&2
  exit 2
fi
module=$1
tree=$2
: "${GITHUB_SHA:?}" "${GITHUB_REF:?}" "${GITHUB_RUN_ID:?}" "${GITHUB_SERVER_URL:?}" "${GITHUB_REPOSITORY:?}"

# GitHub keeps the last snapshot of each pair of correlator and detector, for as long as no other replaces it, and
# merges the ones that share the detector. So both names are fixed: one that changed with the run, or with the name
# of the workflow, would leave the old tree in the graph next to the new one
jq -n --arg module "$module" '
  # A missing field would become the text "null" in the package URL
  def required($field):
    .[$field] | if type == "string" and length > 0 then @uri else error("a dependency has no \($field)") end;

  # A jar is the default type of a Maven package URL; the qualifiers go in alphabetical order
  def package_url:
    [ (.classifier // "" | select(. != "") | "classifier=" + @uri),
      (.type // "jar" | select(. != "jar") | "type=" + @uri) ] as $qualifiers
    | "pkg:maven/\(required("groupId"))/\(required("artifactId"))@\(required("version"))"
      + if $qualifiers == [] then "" else "?" + ($qualifiers | join("&")) end;

  def dependencies($relationship):
    .children[]?
    | { package_url: package_url, relationship: $relationship, scope, dependencies: [.children[]? | package_url] },
      dependencies("indirect");

  input
  | [dependencies("direct")]
  # A new snapshot replaces the previous one, so an empty tree would take the whole module out of the graph
  | if . == [] then error("the tree has no dependencies") else . end
  # Maven prints each jar once, in the branch that won; the merge is for a tree that repeats one
  | group_by(.package_url)
  | map({
      key: .[0].package_url,
      value: {
        package_url: .[0].package_url,
        relationship: (if any(.[]; .relationship == "direct") then "direct" else "indirect" end),
        # Only test is development: provided is still there when the service runs, whoever brings it
        scope: (if all(.[]; .scope == "test") then "development" else "runtime" end),
        dependencies: (map(.dependencies[]) | unique)
      }
    })
  | from_entries as $resolved
  | "\($module)/pom.xml" as $pom
  | {
      version: 0,
      sha: env.GITHUB_SHA,
      ref: env.GITHUB_REF,
      job: {
        id: env.GITHUB_RUN_ID,
        correlator: "dependency-submission \($module)",
        html_url: "\(env.GITHUB_SERVER_URL)/\(env.GITHUB_REPOSITORY)/actions/runs/\(env.GITHUB_RUN_ID)"
      },
      detector: {
        name: "vortex-maven-tree",
        version: "1.0.0",
        url: "https://github.com/caiocv18/vortex/blob/master/scripts/maven-tree-to-snapshot.sh"
      },
      scanned: (now | todate),
      # The path of the pom makes this manifest take the place of the one GitHub reads from the file
      manifests: { ($pom): { name: $pom, file: { source_location: $pom }, resolved: $resolved } }
    }
' "$tree"
