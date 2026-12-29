# Security policy

## Reporting a vulnerability

Report it in private, on GitHub: [open a report](https://github.com/caiocv18/vortex/security/advisories/new), or use **Report a vulnerability** in the repository's Security tab. Only the maintainer sees it. Please do not open a public issue or pull request for it.

Say which service, image tag or commit is affected, how to reproduce the problem and what someone gains with it. If you found a leaked key or password, say where it is, without using it.

Fixes go to `master`, and from there to the `edge` images and the next release. A published release never changes, so it gets no fix. One person maintains the project, with no fixed response time.

## Verifying the images

Each image that [`images.yml`](.github/workflows/images.yml) publishes carries three statements, all signed with the identity of that workflow, without a key ([ADR 0019](docs/adr/0019-signed-images-with-sbom-and-provenance.md)):

| Statement | What it says | Checked by |
|---|---|---|
| Signature | this workflow of this repository published the image | `cosign verify` |
| Provenance (SLSA v1) | the commit and the run that it came from | `cosign verify-attestation` or `gh attestation verify` |
| SBOM (CycloneDX) | the Alpine packages and the jars of the `linux/arm64` image; not the JRE, nor the `linux/amd64` packages | the same two, with the type `https://cyclonedx.org/bom` |

They say where an image came from. They do not say that it is free of vulnerabilities, nor that a tag points to the newest image or to the right service: for that, see [The commit and the service](#the-commit-and-the-service).

**The images published before this policy have no signature and no attestation**, and the commands below fail on them. That includes the releases `0.1.0` and `0.1.1`.

The first commands need [cosign](https://docs.sigstore.dev/cosign/system_config/installation/) 3 and no account. The last two sections use the [GitHub CLI](https://cli.github.com/), which asks for `gh auth login` even when the image is public.

### `edge` and `sha-<commit>`

```bash
identity=https://github.com/caiocv18/vortex/.github/workflows/images.yml@refs/heads/master
issuer=https://token.actions.githubusercontent.com
images=(ghcr.io/caiocv18/vortex-{application,authorization,alerting}-service:edge)

cosign verify --certificate-identity "$identity" --certificate-oidc-issuer "$issuer" "${images[@]}" &&
  cosign verify-attestation --type https://slsa.dev/provenance/v1 \
    --certificate-identity "$identity" --certificate-oidc-issuer "$issuer" "${images[@]}" > /dev/null &&
  cosign verify-attestation --type https://cyclonedx.org/bom \
    --certificate-identity "$identity" --certificate-oidc-issuer "$issuer" "${images[@]}" > /dev/null &&
  echo "verified" || { echo "NOT verified" >&2; false; }
```

One image that fails one check is enough for `NOT verified` and an exit code other than zero.

`edge` moves on every publish, and a new image waits a few minutes for its signature. To run exactly what you verified, use the digest that `cosign verify` prints: `ghcr.io/caiocv18/vortex-application-service@sha256:...`.

### Releases

The same commands, with the image tag of the release and, in the identity, the git tag that published it:

```bash
identity=https://github.com/caiocv18/vortex/.github/workflows/images.yml@refs/tags/vX.Y.Z
```

This is the identity of `X.Y.Z`, `X.Y` and `latest`, and also of `sha-<commit>` when that commit is the one released: the release publishes that tag again, over the one from `master`.

### The commit and the service

The tag is not part of what gets signed. Whoever can write packages can point `edge` at an older image of this repository, or put the image of one service under the name of another, and the commands above still pass. To tell, check the commit you expect, here the newest one of `master`, and read the name under which the image was published:

```bash
identity=https://github.com/caiocv18/vortex/.github/workflows/images.yml@refs/heads/master

commit=$(gh api repos/caiocv18/vortex/commits/master --jq .sha) &&
  gh attestation verify oci://ghcr.io/caiocv18/vortex-application-service:edge --repo caiocv18/vortex \
    --cert-identity "$identity" --source-digest "$commit" \
    --format json --jq '.[].verificationResult.statement.subject[].name'
```

It fails when the image comes from another commit, which is also what happens in the minutes between a merge and the new `edge`. The name it prints has to be the one you asked for, here `ghcr.io/caiocv18/vortex-application-service`. For another commit, write the whole SHA; for a release, use its identity too. It does not tell apart two builds of the same commit, such as the weekly ones.

Without an account, both `cosign` commands take the commit too, in `--certificate-github-workflow-sha`.

### Reading the SBOM

```bash
identity=https://github.com/caiocv18/vortex/.github/workflows/images.yml@refs/heads/master

gh attestation verify oci://ghcr.io/caiocv18/vortex-application-service:edge --repo caiocv18/vortex \
  --cert-identity "$identity" --predicate-type https://cyclonedx.org/bom \
  --format json --jq '.[0].verificationResult.statement.predicate' > sbom.cdx.json
```

Keep `--cert-identity`: without it, `gh` accepts an SBOM attested by any workflow, on any branch of the repository.
