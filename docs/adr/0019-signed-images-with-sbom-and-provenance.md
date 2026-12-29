# 19. Signed images, with an SBOM and provenance

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

Three public images leave this repository ([ADR 0004](0004-multi-arch-images-on-ghcr.md)), and nothing ties them to it. Someone with a token that writes packages could push another image under `edge` or `latest`, and whoever pulls it could not tell. ADR 0004 left provenance and SBOM out because they needed their own decision on signing and verification. This is that decision.

Facts that shaped it, as of 2026-12-28:

- For the three `edge` images, `cosign verify` answers "no signatures found" and `gh attestation verify` gets a 404.
- GHCR has no referrers API (404). A signature or an attestation goes into an index under the tag `sha256-<digest>`, which each upload reads, changes and writes back.
- `gh attestation verify` asks for a GitHub login, even for a public image. `cosign verify-attestation` reads the same attestations from the registry, without an account.
- `cosign verify` looks only for a signature. On an image that has attestations and no signature, it answers "no matching signatures exist".
- `actions/attest-build-provenance` and `actions/attest-sbom` are now only wrappers around `actions/attest`, which their release notes recommend for new workflows.
- Trivy, already pinned by hash in the workflow, writes CycloneDX. Its lists for the arm64 `edge` images have 307 components (application), 343 (authorization) and 238 (alerting): the Alpine packages and the jars, but not the Temurin JRE. The three pass the official CycloneDX 1.7 schema.
- To name a jar that carries no Maven metadata, Trivy uses a Java database, a download of 975 MB.

## Decision

- **Two more jobs in `images.yml`, after `publish`**, each with one leg per image:

  | Job | Permissions | What it does |
  |---|---|---|
  | `sbom` | `packages: read` | Trivy lists the published image, by digest, as CycloneDX; the file goes on as an artifact |
  | `attest` | `id-token: write`, `attestations: write`, `packages: write` | attests the provenance and the SBOM, signs the image and verifies all three |

- **The index digest is what gets signed**, the one that `publish` returned. It covers both platforms, whatever tag points to it: the tags themselves are not signed.
- **Keyless.** Sigstore certifies the workflow's OIDC token for a few minutes and logs the signature in a public log, so there is no key to keep or to lose. The certificate names the workflow and the ref: `https://github.com/caiocv18/vortex/.github/workflows/images.yml@refs/heads/master`, or `@refs/tags/vX.Y.Z` for a release.
- **Provenance and SBOM through `actions/attest`**, stored in GitHub and in the registry. The provenance names the repository, the commit, the workflow and the run.
- **The image signature through `cosign`**, so that `cosign verify`, the shortest check, works on these images. It proves nothing that the provenance does not.
- **The SBOM covers `linux/arm64` only**, the platform that is also scanned and that the demo will run. Its `metadata.component` says so (`arch=arm64`). The jars are the same on both platforms, because they are compiled once (ADR 0004); the Alpine packages of `linux/amd64` are not listed.
- **Whatever runs in `attest` can sign as this workflow**, so the job has no checkout and no build code. It runs `actions/*`, `docker/login-action`, which `publish` already trusts with the same registry token, and the `cosign` binary. It signs an SBOM only if the file says it describes that very image.
- **`sbom` is a job of its own, without the database cache of `scan`.** Any job of a `master` run can write the Actions cache, and this file gets signed.
- **One upload after the other, in the same job**, because the three rewrite the same index.
- **The job ends by verifying what it published**, with the exact identity and the commands of [SECURITY.md](../../SECURITY.md): `cosign` for the copies in the registry, `gh attestation verify` for those that GitHub keeps.
- **`cosign` from its release binary**, version 3.1.7, checked against a SHA-256 written in the workflow, as with Trivy. That hash was verified once in two ways, against GitHub's attestation of the release and against the release's Sigstore bundle:

  ```bash
  gh release verify-asset v3.1.7 cosign-linux-amd64 --repo sigstore/cosign
  uvx sigstore verify identity --bundle cosign-linux-amd64.sigstore.json \
    --cert-identity keyless@projectsigstore.iam.gserviceaccount.com \
    --cert-oidc-issuer https://accounts.google.com cosign-linux-amd64
  ```

  The second command is another implementation of Sigstore, in Python: a `cosign` that checks itself proves nothing.

## Alternatives considered

- **BuildKit's own provenance and SBOM** (`provenance: true`, `sbom: true`). Nobody signs them, so whoever can push an image can push them too, and they add `unknown/unknown` entries to the index.
- **GitHub's attestations alone, without `cosign`.** One binary less next to the token that signs, the same identity in the certificate, and still no account needed, through `cosign verify-attestation`. What would be lost is `cosign verify`, which refuses an image without a signature. It was the closest call here, and the one to return to if that binary ever costs more than that.
- **`cosign` with a key pair.** One more secret to store and to rotate, and a leak would sign anything.
- **`sigstore/cosign-installer`.** One more third-party action beside a write token. ADR 0004 turned down `trivy-action` for the same reason.
- **Signing inside `publish`.** It would give `id-token: write` to the job that runs four Docker actions.
- **The CycloneDX plugins for Maven and npm.** The Maven one does not see the Alpine packages, and in two of the three images Maven runs inside BuildKit. The frontends have no published image.
- **Building in a reusable workflow.** By GitHub's documentation, attestations alone reach SLSA v1.0 Build Level 2, and a build isolated in a reusable workflow reaches Level 3. It is a larger change to `publish`, and it can come later: only the identity to verify would change.

## Consequences

- **None of this can be proven in a pull request.** `publish`, `sbom` and `attest` run only on `master` and on release tags, so the first run after the merge is the first signature.
- An image is public before it is signed. Between `publish` and the end of `attest`, a few minutes, `edge` points to an image that does not verify yet, and if `attest` fails it stays that way until the failed jobs run again.
- A signature says where an image came from, not that it is safe. A compromised dependency goes into the build and gets signed with the rest.
- **The check says where a digest came from, not what its tag should be.** Someone with a token that writes packages can no longer pass off an image built elsewhere to whoever verifies it, but can still point `edge` at an older signed image, or put the signed image of one service under the name of another. On a local registry, with the images of another project, `cosign verify` and `cosign verify-attestation` passed in both cases. Running an old `master` run again moves `edge` back in the same way. The provenance carries the commit and the name of the image, and SECURITY.md shows how to check both; two builds of the same commit differ only in the run.
- **The identity of a release does not say that its commit went through `master`.** The workflow that runs is the one in the tagged commit, and the only ruleset covers the default branch ([ADR 0005](0005-master-ruleset-dependabot-and-immutable-releases.md)). Whoever can push a `vX.Y.Z` tag can publish `latest`, as before, and now with a valid signature. A ruleset for the `v*` tags would close it; that is a repository setting, not part of this change.
- A release publishes the `sha-<commit>` of its commit again, so that tag goes from the identity of `master` to the one of the release.
- The SBOM has the gaps of its scanner: no JRE and no `linux/amd64`.
- Each publish leaves one more tag, `sha256-<digest>`, in each package. Without that tag nobody finds the signature; GitHub keeps its own copy of the attestations.
- The signatures and the certificates, with the repository, the commit and the run, stay in a public log for good. All of it was already public.
- Renaming `images.yml` changes the identity: the last step of `attest` fails until it and SECURITY.md follow, and the older images keep the old name.
- The images published before this record, `0.1.0` and `0.1.1` included, stay unsigned. Signing them now would vouch for builds that this job never saw.
- Nothing in this repository verifies an image before running it yet. The demo instance is the first candidate.
- `sbom` downloads the Java database once per image on every publish.
- Dependabot sees `actions/attest`, but not the version and the hash of `cosign`: they are bumped by hand, after the two commands above.

## References

- `.github/workflows/images.yml`: the jobs `sbom` and `attest`
- [SECURITY.md](../../SECURITY.md): the commands that verify the three images
- ADR 0004, the images and the pinned Trivy
- actions/attest: https://github.com/actions/attest/tree/v4.2.2
- cosign, how signatures are stored: https://github.com/sigstore/cosign/blob/v3.1.7/specs/BUNDLE_SPEC.md
- cosign, `verify` keeps only the signatures: https://github.com/sigstore/cosign/blob/v3.1.7/cmd/cosign/cli/verify/verify.go
- GitHub, *Artifact attestations*: https://docs.github.com/en/actions/concepts/security/artifact-attestations
- CycloneDX 1.7: https://cyclonedx.org/docs/1.7/json/
