# Vortex Helm chart

The light mode of Vortex on Kubernetes, for a local or study cluster: both back ends, both front ends and the authorization service's PostgreSQL, with no messaging and no alerting service. Why it looks like this: [ADR 0023](../../docs/adr/0023-helm-chart-for-the-light-mode.md).

| Workload | Runs | Service port | Memory limit |
|---|---|---|---|
| `vortex-app` | Application service, profiles `dev,leve`, stock in an in-memory H2 | 8080 | 768 MiB |
| `vortex-auth` | Authorization service, profile `leve` | 8081 | 512 MiB |
| `vortex-auth-db` | PostgreSQL 18 with a volume of 1 GiB; a NetworkPolicy lets only `vortex-auth` in | 5432 | 256 MiB |
| `vortex-front-app` | Main front end (nginx) | 5173 | 32 MiB |
| `vortex-front-auth` | Login front end (nginx) | 3001 | 32 MiB |

## Try it in one command

```bash
./scripts/k8s-smoke.sh
```

It creates a kind cluster, installs the chart, signs a user up, logs in, lists the products and deletes the cluster, also when it fails or is interrupted (after a `kill -9`, the next run says how to delete the cluster and the folder with the keys). It needs Docker 28 or later, kind, Helm 4, kubectl, openssl, curl and jq, the four HTTP ports above free on the machine and about 2 GB of memory. Run it with no other build going on.

`./scripts/k8s-smoke.sh --without-jwt-secret` leaves the key pair out and has to fail, naming the pods that did not become ready. `WAIT_TIMEOUT=90s` shortens the wait.

## Install it in a cluster of yours

From the repository root, in one terminal: the steps share a temporary folder, so that the private key never touches the repository. The front ends have no published image, so build them and hand them to the cluster (here, kind):

```bash
dir=$(mktemp -d)
docker build -t vortex-front-app:local frontend/vortex-application-service
docker build -t vortex-front-auth:local frontend/vortex-authorization-service
docker image save --platform "$(docker version --format '{{.Server.Os}}/{{.Server.Arch}}')" \
  -o "$dir/fronts.tar" vortex-front-app:local vortex-front-auth:local
kind load image-archive "$dir/fronts.tar" --name <cluster>
```

The chart creates no credential. Make the two Secrets first:

```bash
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$dir/privateKey.pem"
openssl pkey -in "$dir/privateKey.pem" -pubout -out "$dir/publicKey.pem"
kubectl create namespace vortex
kubectl -n vortex create secret generic vortex-jwt --from-file "$dir/privateKey.pem" --from-file "$dir/publicKey.pem"
openssl rand -hex 24 | tr -d '\n' | kubectl -n vortex create secret generic vortex-auth-db --from-file password=/dev/stdin
rm -r "$dir"
```

Then install, and follow the notes it prints to forward the ports:

```bash
helm install vortex charts/vortex -n vortex --wait \
  --set secrets.jwt=vortex-jwt --set secrets.database=vortex-auth-db
```

## Values

| Value | Default | What it is |
|---|---|---|
| `secrets.jwt` | none, required | Secret with `privateKey.pem` and `publicKey.pem`. A pod waits, without starting, until it has the keys it mounts |
| `secrets.database` | none, required | Secret with `password`. PostgreSQL reads it only on the first start of its volume |
| `images.app.tag`, `images.auth.tag` | the chart's `appVersion` | A `sha-` tag that `images.yml` published |
| `images.frontApp`, `images.frontAuth` | `vortex-front-app:local`, `vortex-front-auth:local` | The images built above |
| `images.authDb` | `postgres:18.6-alpine` | The image of `docker-compose.auth.yml`; Dependabot updates it there, not here |
| `database.storage` | `1Gi` | Volume of the authorization service's PostgreSQL |
| `resources.*` | see `values.yaml` | Requests and limits per workload |

## Limits

- The stock starts over every time `vortex-app` restarts, and that Deployment has one replica on purpose: each JVM holds its own H2.
- The names are fixed, so a namespace takes one release. The main front end's nginx looks for `vortex-app` by name.
- The front ends call `http://localhost:8080` and `http://localhost:8081`, addresses that enter at build time. Forward the ports to the same numbers; there is no Ingress.
- The application runs with its development profile. Do not expose it outside the cluster.
- The NetworkPolicy only counts where the cluster's network enforces it, as the one in kind does. Elsewhere Kubernetes accepts it without a warning, every pod reaches PostgreSQL, and the password is its only protection.
- `appVersion` pins the back ends to one commit, while the front ends come from your working tree. Build them from a tree close to that commit.
- `helm uninstall` leaves the database volume. To start over: `kubectl -n vortex delete pvc data-vortex-auth-db-0`.
