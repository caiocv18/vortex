# 23. A Helm chart of our own for the light mode

- **Status:** Accepted
- **Date:** 2026-12-29

## Context

The repository had no Kubernetes manifest that worked. It had an early study in [docs/archive/KUBERNETES_GUIDE.md](../archive/KUBERNETES_GUIDE.md), written for Oracle, Kafka and nodes with 16 GB, and a Deployment in the authorization service's README with no database password and no RSA keys. The goal now is smaller: the system packaged for Kubernetes, in a form that anyone can install and that a script can prove on a laptop.

Facts that shaped the decision, as of 2026-12-29:

- The light mode is the smallest complete Vortex: two back ends, two front ends and one PostgreSQL, about 650 MB outside Kubernetes. The application keeps its stock in an in-memory H2.
- `images.yml` publishes the back ends on GHCR, with a `sha-` tag per commit of `master` that gets its own run (ADR 0004). The front ends have a Dockerfile and no published image.
- The addresses of the back ends enter the front ends at build time. Without the variables they are `http://localhost:8080` and `http://localhost:8081`, the ports of the light mode.
- The nginx of the main front end forwards `/api/` to the host `vortex-app`, and it does not start when that name does not resolve.
- The published authorization image carries no RSA key pair, and its `leve` profile has a default database password written in the repository.
- Since August 28, 2025, the free images of Bitnami on Docker Hub come only under the `latest` tag, meant for development. The versioned ones moved to `bitnamilegacy`, which gets no updates. Its current PostgreSQL chart (18.12.34, of 2026-12-12) points at `bitnami/postgresql:latest`.

## Decision

- **One chart, `charts/vortex`, with templates of our own**: four Deployments, one StatefulSet and a Service for each. No dependency on another chart. The alerting service stays out, because the light mode runs without messaging.
- **The images are pinned by commit.** `appVersion` holds the `sha-` tag of the two back ends, while `version` is the one version of the repository. The front ends are built from the working tree, one at a time, and loaded into the cluster.
- **One replica of the application, not configurable**, with the `Recreate` strategy: a second JVM would answer with another stock.
- **Fixed names.** The Service has to be `vortex-app`, so the others follow the same pattern instead of taking the release name.
- **No credential in the chart.** The RSA key pair and the database password come from two Secrets that exist before the installation. Their names have no default: without them `required` stops Helm with a message that says what to create. The pods mount the keys by name, so one that is missing from the Secret stops them before they start. The application mounts only the public key.
- **The probes follow what each service can fix.** Each back end has four minutes to start. The liveness probe of the authorization service leaves the database out (`/q/health/live`), because restarting it does not bring PostgreSQL back; the readiness probe includes it.
- **The least each pod needs**: the memory limits of the light mode's containers, no root and no capability, which the `restricted` pod security standard asks for, plus a read-only root file system and no service account token. One NetworkPolicy lets only the authorization service reach PostgreSQL.
- **`scripts/k8s-smoke.sh` is the proof.** In a kind cluster that it creates and always deletes, it installs the chart in a namespace that enforces `restricted`, waits for the five pods, signs a user up, logs in, lists the products through the Service and through the front end's nginx, and checks that the other three pods cannot reach the database. It runs on a developer machine, not in CI.

## Alternatives considered

- **A third-party chart or an operator for PostgreSQL.** The Bitnami chart was the usual choice and is still published, but its free image has no versioned tag: a new pull could bring another major version of PostgreSQL, which refuses the volume of the previous one. An operator such as CloudNativePG brings its own controller and resource types, for one database that used 38 to 61 MiB. The StatefulSet here takes one page and repeats the settings of `docker-compose.auth.yml`.
- **Plain manifests or Kustomize.** Both apply the YAML as it is: a missing Secret name would only show up as a pod that does not start. Helm refuses before creating anything, and installs and removes the whole as one release.
- **The production stack, or the cloud profile.** Oracle alone has a limit of 3 GB in the Compose stack. The `cloud` profile needs a second database, the public address and AWS queues, and ADR 0006 already gives it a machine.
- **Publishing the front ends on GHCR.** Their addresses are part of the build (ADR 0007), so a published image would work only on `localhost`, with these ports. It would add two images to build, scan and keep, and a public package on GHCR cannot become private again.
- **Generating the key pair and the password in the chart** (`genPrivateKey`, `randAlphaNum`). Helm would store both in the release, and each upgrade would generate new ones unless the template looked the old ones up.
- **An Ingress.** It needs a controller and host names, and the front ends would still call `localhost`. Four forwarded ports do the same.
- **A kind job in the pull request.** It would create a cluster and build two front ends for a folder that rarely changes. The gap this leaves is written below.

## Consequences

- Measured in three complete runs on 2026-12-28 and 29, with kind v0.33.0 (Kubernetes v1.37.0) in WSL2 with 4 CPUs: 1.38 to 1.72 GiB in the node with everything running, 579 to 724 MiB of it in the five containers. In the last run these were application 328, authorization 203, PostgreSQL 38 and nginx 5 each.
- The whole script takes from four to eight minutes with the base images already downloaded: 231 and 235 seconds in two runs, 463 in another one, for a reason that was not found. Loading the images into the node is almost half of it (98 to 200 seconds).
- With other builds running it may not finish: one run was stopped after almost nine minutes, still loading images, and in another kind failed to create the cluster (`TLS handshake timeout`).
- Nothing in CI notices when a change in a service breaks the chart, such as a renamed variable. The script notices it at once only for the front ends, which it builds from the working tree. A change in a back end reaches it after the merge, when `images.yml` has published the commit and `appVersion` moves to it. A change in `docker-compose.auth.yml` has to be copied to the chart by hand first, because the chart has its own tag and settings for PostgreSQL.
- The chart does not follow `master`. Moving it means choosing a commit whose two images exist, changing `appVersion` and running the script. Until then the script tests the front ends of the working tree against the back ends of that commit, and a change that needs both sides breaks without an error: a back end older than the `Idempotency-Key` of the movements ignores the header.
- Dependabot does not see the PostgreSQL tag of `values.yaml` nor the node image of the script. The first is bumped together with `docker-compose.auth.yml`, the second together with kind.
- The application runs with its `dev` profile, so the chart is not for an exposed cluster. That needs the `cloud` profile, another database for the stock and front ends built for the public address, and it is a different decision.
- The NetworkPolicy only works where the cluster's network enforces it. The one in kind does.

## References

- `charts/vortex/` and `scripts/k8s-smoke.sh`
- ADR 0004, the published images; ADR 0006, the cloud instance; ADR 0007, addresses written at build time
- Helm, `required`: https://helm.sh/docs/howto/charts_tips_and_tricks/
- Kubernetes, *Pod Security Standards*: https://kubernetes.io/docs/concepts/security/pod-security-standards/
- kind, *Known Issues*, loading images from the containerd image store: https://kind.sigs.k8s.io/docs/user/known-issues/
- Bitnami, changes to the catalog: https://github.com/bitnami/charts/issues/35164
