# 20. Secret and dependency review in pull requests

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

Nothing looked at what a pull request brings in before it reached `master`. Trivy, CodeQL and the Dependabot alerts report what is already there, and nobody searched the history for secrets: in July 2025 the pair made to sign the JWTs was committed to this public repository and stayed for three days ([exposed-keys.md](../security/exposed-keys.md)).

Facts that shaped the decision, as of 2026-12-28:

- GitHub's secret scanning looks for the formats of service providers; a plain private key is not one of them.
- gitleaks 8.30.1 with its default rules, run as decided below, finds 28 lines in the history of `master` at `0577961` (615 commits read, merges not counted): the key of July 2025, the key of the authorization service's test suite, and 26 lines that are not live secrets.
- Without `--log-opts`, gitleaks reads `git log --all`: every branch that a full checkout fetches, not only the pull request.
- gitleaks looks for secrets in the lines that `git log -p` shows as added. By default git shows none for a file that only moved, and none for a file that is binary, which a NUL byte or a `.gitattributes` line (`-diff` or `binary`) is enough to make it. In a test, moving the test key out of its folder with `git mv` gave no finding, and neither did a new key committed with a `*.txt -diff` line.
- When `git log` fails halfway, gitleaks prints the error, scans what it received, says "no leaks found" and exits 0. A shallow clone gives the same green answer over one commit.
- The dependency graph already sees the npm lockfiles, the Python locks and requirements, the poms and the workflows. From a pom it knows only the versions written there: 59 of the 72 non-test dependencies that the three services declare leave theirs to the Spring Boot parent or to a BOM, and the graph lists them with no version and no advisory. The change of the Spring Boot parent itself, in #177, does not show in it at all.
- The high and critical advisories that still apply to `master`, in `orjson` 3.13.0 and in `jjwt-impl` 0.13.0, have no fixed release and are dismissed in [alert-triage.md](../security/alert-triage.md).
- A required check whose workflow never starts stays pending forever (ADR 0001).

## Decision

- **One workflow, `.github/workflows/security.yml`**, with two jobs that hold `contents: read` and nothing else. It runs on every pull request, on `master` and by hand, with no `changes` job, so the ruleset can require both checks.
- **`dependency-review`**, on pull requests only: `actions/dependency-review-action`, pinned by commit. It asks GitHub which dependencies the pull request adds and fails on a high or critical advisory. It keeps the action's default scope, `runtime`, and writes no comment.
    - The OpenSSF scorecard is off. It is only informative, but the action looks up projects at `api.deps.dev`, and a request that gets no answer there fails the whole check.
    - No advisory is allowed in advance. The action looks only at what a pull request adds, so what is already on `master` does not block. When a dismissed advisory does block, its id goes into `allow-ghsas` with the reason in a comment.
- **`gitleaks`**: the binary from the release, checked against a SHA-256 written in the workflow, as `images.yml` does with Trivy (ADR 0004).
    - It reads only the ancestors of `HEAD` (`--log-opts="--full-history --no-renames --text HEAD"`), which on a pull request is its merge with `master`. A secret in some other branch does not fail every open pull request.
    - `--no-renames` shows a moved file as a new one, so a key that leaves the exempt path fails in the new one. `--text` shows every file as text, whatever `.gitattributes` says, so an attribute cannot hide a key.
    - It reads the whole history on every run (15 MB, in six seconds on a developer machine), so a key that a pull request adds in one commit and deletes in the next still fails.
    - The job fails when the clone is shallow, when gitleaks logs an error or when it reads no commit.
    - `--ignore-gitleaks-allow` turns off the `gitleaks:allow` comment, so this repository writes its exemptions only in the two files below. The default rules bring some of their own (see Consequences).
- **Two files of exemptions, with different reach:**
    - `.gitleaks.toml` extends the default rules and frees one rule in one file: `private-key` in `src/test/resources/jwt-test/privateKey.pem`, so the test pair can be replaced.
    - `.gitleaksignore` frees old findings by fingerprint (commit, file, rule and line), each one opened and checked, with its reason in a comment. A new key in the very path of the July 2025 one fails.

To bump gitleaks, compare the SHA-256 in the release's `checksums.txt` with the digest that GitHub shows for the asset (`gh api repos/gitleaks/gitleaks/releases/tags/v<version> --jq '.assets[] | [.name, .digest] | @tsv'`), change `GITLEAKS_VERSION` and `GITLEAKS_SHA256` together, and expect the new rules to find old lines. The releases carry no signature and no attestation, so this proves which file runs, not who built it.

## Alternatives considered

- **`gitleaks/gitleaks-action`.** Free on a personal account, but under its own license instead of MIT, and it chooses and downloads the binary by itself: pinning the action does not pin what runs. ADR 0004 turned down `trivy-action` for the same reason.
- **Only the commits of the pull request** (`origin/master..HEAD`). Faster, but the range changes with the event, and a new rule would never see the old commits. The whole history costs seconds.
- **A baseline file (`--baseline-path`) with the old findings.** It does the same as the fingerprints, in a JSON report that has no room for a reason.
- **Freeing the old findings by path.** One line instead of many, but it would also free the next secret written there.
- **Rewriting the history to drop the July 2025 key.** Turned down in [exposed-keys.md](../security/exposed-keys.md).
- **`--remerge-diff`, so that gitleaks also reads what a merge commit writes.** `git log -p` shows no diff for merges, so a secret typed while resolving a conflict passes. With the option gitleaks found it in a test, but it reported the path as `b/c.txt`, so it does not fully understand that format, and a merge it cannot read would block every pull request. The gap is accepted.
- **Failing on development dependencies too.** Most of the npm packages are build and test tools that never ship, and Dependabot still watches them.

## Consequences

- A pull request that adds a runtime dependency with a high or critical advisory fails, even if the advisory has no fix, as long as the dependency graph knows its version. By the API the action reads, only #153 of the last 30 merged pull requests would fail today, because it added a lock file with `orjson` 3.13.0.
- **In Maven, `dependency-review` sees only the versions written in the poms.** A dependency without one, an upgrade of the Spring Boot parent and every jar that comes in through a parent, a BOM or another dependency pass, vulnerable or not. Trivy is what points those jars out (`images.yml`), after the merge and only when a fix exists, and it reports without failing.
- `generic-api-key` reacts to any long value next to words such as `key`, `token` or `secret`. Expect false positives in test data and hashes: build the value in the test or change the line before pushing. If the commit is already public, add its fingerprint in a later commit.
- A fingerprint names a commit. A squash or a rebase writes another one and brings the finding back, so a pull request that adds a fingerprint of its own goes in with a merge commit. Moving a file that has a freed line also brings the finding back, in the new path, and asks for a new fingerprint.
- A pull request can change the exemption files that judge it. In a repository with one owner, the diff is the control.
- gitleaks misses some secrets, and this is accepted:
    - in the paths that its default configuration skips, some of them text: `package-lock.json`, SVG and other images, fonts, PDF and Office files, `mvnw`, `node_modules/`, and any path with `gitleaks.toml` in it. A registry token in a lockfile URL passes;
    - in the commit message, because only the files are searched;
    - in the text that exists only in a merge commit;
    - in a compressed file, or in a key in a binary format, such as DER, which has no header to recognize.
- A finding is a leaked secret even if the pull request is closed: GitHub keeps the commits of a pull request. Replace the secret first, and record a key in `exposed-keys.md`.
- Dependabot does not see the gitleaks version and hash: they are bumped by hand.
- Requiring the two checks is a `PUT` of the whole ruleset (ADR 0005). Before it, `gitleaks` must be green on `master` and `dependency-review` on a pull request (it does not run on `master`), and each one must have failed on a throwaway pull request made to fail it.

## Amendment (2026-12-28): Dependabot also points out the jars that no pom declares

Consequences says that Trivy is what points out the jars that come in through a parent, a BOM or another dependency. Since `dependency-submission.yml` sends the resolved Maven tree of the three back ends to the dependency graph ([ADR 0005](0005-master-ruleset-dependabot-and-immutable-releases.md), amendment of the same day), Dependabot raises an alert for them too, whether or not a fix exists.

Both still come after the merge, and neither one fails a build. The tree is never sent from a pull request, so what `dependency-review` misses in Maven stays as written above.

## References

- `.github/workflows/security.yml`, `.gitleaks.toml` and `.gitleaksignore`
- ADR 0001, the rule against `paths` in `on:`; ADR 0004, the pinned binary; ADR 0005, the ruleset
- gitleaks, configuration and `.gitleaksignore`: https://github.com/gitleaks/gitleaks/tree/v8.30.1. The paths it always skips: https://github.com/gitleaks/gitleaks/blob/v8.30.1/config/gitleaks.toml
- git, `--text` and `--no-renames`: https://git-scm.com/docs/git-log. The `diff` attribute: https://git-scm.com/docs/gitattributes
- gitleaks-action license: https://github.com/gitleaks/gitleaks-action/blob/v3.0.0/LICENSE.txt
- actions/dependency-review-action: https://github.com/actions/dependency-review-action/tree/v5.0.1
- GitHub, *Dependency review*: https://docs.github.com/en/code-security/concepts/supply-chain-security/dependency-review
