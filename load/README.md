# Load test

Two [k6](https://k6.io) runs against the main application, on a PostgreSQL seeded with 2,000 products and 20,000 stock movements: one on the two report endpoints, the other on the paged movement list. They exist to put a number on those endpoints before and after a change; the numbers themselves are in [docs/performance/n-plus-one.md](../docs/performance/n-plus-one.md).

## Layout

| Path | What it holds |
|---|---|
| `docker-compose.yml` | Project `perf`: the throwaway PostgreSQL `perf-db` (port 5433) and the `k6` service |
| `k6/relatorios.js` | Two scenarios at a constant arrival rate, one per report, with the service level objective as thresholds |
| `k6/movimentos.js` | The same for the first page of `GET /api/movimentos`, one scenario with `size=20` and one with `size=100` |
| `k6/common.js` | What both scripts share: login, request, pace of a scenario and summary |
| `perf.sh` | Writes `load/.env`, starts and stops the application on `perf-db`, registers the load user |
| `.env.example` | Shape of `load/.env`, which holds every credential and stays out of git |
| `results/` | Output of a run (k6 summary, application log, flight recording); git-ignored |

The seed is not here: it is the Flyway migration `db/perf/V1000__seed_perf_data.sql` of the application, applied only with the `perf` profile, and checked by `PerfProfileSeedTest`. It uses `generate_series` and modular arithmetic, with no `random()`, so every run measures the same rows.

## What runs where

The launcher never starts the main application on PostgreSQL, so the application under test is started by hand, from the jar the light mode extracted, with the same JVM flags (`-XX:+UseSerialGC -Xss512k -XX:ReservedCodeCacheSize=64m -XX:MaxMetaspaceSize=192m -Xmx320m`) and the profiles `dev,leve,postgres,perf`. The authorization service is the launcher's: the application validates the token there on every request, so it is part of what is measured.

| Piece | Port | Started by |
|---|---|---|
| Authorization service and its PostgreSQL | 8081, 5432 | `start-vortex.sh` |
| `perf-db` | 5433 | `docker compose -f load/docker-compose.yml` |
| Main application | 8080 | `load/perf.sh app` |
| `otel-lgtm` (Grafana, Tempo) and `otelcol` (OTLP) | 3030, 4318 | `infra/docker/docker-compose.observabilidade.yml` |

All of it needs about 3 GB of memory in the WSL VM, most of it for `otel-lgtm`.

## Run it

From the repository root, each command on its own:

```bash
./start-vortex.sh --modo leve -e dev -m none --no-interaction
```

```bash
./load/perf.sh env
```

```bash
./load/perf.sh stop-h2
```

```bash
docker compose -f load/docker-compose.yml up -d --wait perf-db
```

```bash
docker compose -f infra/docker/docker-compose.observabilidade.yml up -d
```

```bash
./load/perf.sh app
```

```bash
./load/perf.sh register
```

```bash
docker compose -f load/docker-compose.yml --profile run run --rm k6
```

```bash
./load/perf.sh stop
```

`-m none` matters: without it `--no-interaction` starts Kafka. `perf.sh env` and `perf.sh register` are needed once; `env` refuses to replace an existing `load/.env`, and `register` fails with a 400 for a user that already exists.

The two reports have different paces on purpose. One profit report keeps a database connection for seconds, and the pool has five: at two requests per second the run would measure the queue for a connection and end in errors, not the report. Start the application again before each run you want to compare, so every run begins from the same cold JVM and the same warm-up.

The `k6` service runs `relatorios.js`. `K6_SCRIPT` picks another script of `k6/`, here the movement list:

```bash
K6_SCRIPT=movimentos.js docker compose -f load/docker-compose.yml --profile run run --rm k6
```

Before the load it reads one page of each size and stops when the answer is not a 200, or when the page comes back short: an application on the demo data (20 movements) would meet every threshold without measuring anything.

k6 exits with 99 when a threshold fails. The summary, without the access token k6 keeps from its setup, goes to `load/results/summary.json`, and the flight recording to `load/results/baseline.jfr` when the application stops. Open the recording with JDK Mission Control or `jfr summary load/results/baseline.jfr`.

### Settings

Environment variables of the `k6` service, with their defaults (`K6_SCRIPT` is read by Compose, the others by the scripts):

| Variable | Default | Meaning |
|---|---|---|
| `K6_SCRIPT` | `relatorios.js` | The file of `k6/` to run |
| `LUCRO_EVERY` | `10s` | One request of the profit report every this long |
| `TIPO_RATE` | `2` | Requests per second of the report by type |
| `MOVIMENTOS_RATE` | `2` | Requests per second of the movement list, for each of the two page sizes |
| `WARMUP` | `60s` | Both scenarios run this long first, at the same pace, outside every threshold |
| `DURATION` | `5m` | Length of the measured part; with the warm-up, keep the run under the 15 minutes an access token lasts |
| `PRODUCT_TYPE_ID` | `1` | Product type of the report by type; every type has 200 products |
| `SUMMARY_FILE` | `/results/summary.json` | Where the summary is written, inside the container |

## Count the queries of one request

Time and query count are measured in different runs, because counting changes the timing. `app --calibrate` samples every trace (the `perf` profile samples 5%) and makes Hibernate log its statement count for each session, with no flight recording:

```bash
./load/perf.sh app --calibrate
```

Call the endpoint once with a token of the load user, then read the count from either side:

- in `load/results/app.log`, the `org.hibernate.session.metrics` entry of the request has a line `executing <n> JDBC statements`;
- in Grafana (`http://localhost:3030`, Explore, Tempo), the trace of the request has one span per statement.

Stop it with `./load/perf.sh stop` before a timed run.

## Clean up

```bash
docker compose -f load/docker-compose.yml down -v
```

```bash
docker compose -f infra/docker/docker-compose.observabilidade.yml down
```

```bash
./start-vortex.sh --stop
```

`down -v` drops the volume of `perf-db`, and with it the seeded database; nothing else lives there. Run it too after a pull that adds a migration: Flyway refuses a new `V<n>` below the `V1000` already applied. The launcher's `--stop` leaves `perf-db`, `otel-lgtm` and `otelcol` alone, because none of their names contains "vortex".

## Limits

- Everything runs on one machine over the loopback: the numbers hold for comparing two versions of the code on that machine, not as an absolute latency.
- The flags are the light mode's, with a 320 MB heap, and the run uses no AOT cache (the cache the launcher trains is for other profiles).
- The flight recording with `settings=profile` adds its own overhead, the same in every run that records.
