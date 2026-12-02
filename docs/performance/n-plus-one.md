# The N+1 queries of the reports: baseline

The two report endpoints run one query per product. This page records how much that costs today, measured on 2026-12-01 on commit `e0dafc7` plus the load test itself, so the fix has something to be compared with. Nothing here changes the reports.

## What the code does

`RelatorioService` builds both reports in a loop over the products:

| Report | Endpoint | Queries for N products of T product types |
|---|---|---|
| Profit by product | `GET /api/relatorios/lucro-por-produto` | 1 `findAll`, 2 sums per product, 1 load per product type: **1 + 2N + T** |
| Products by type | `GET /api/relatorios/produtos-por-tipo?tipoProdutoId=` | 1 type, 1 list of its N products, 1 count per product: **2 + N** |

[ADR 0009](../adr/0009-native-opentelemetry-without-an-agent.md) saw the first formula on the demo data: 51 statements for 20 products and 10 types.

## How it was measured

The whole procedure, with the commands, is in [load/README.md](../../load/README.md). In short:

- **Data:** the `perf` profile adds the Flyway migration `V1000__seed_perf_data.sql`: 10 product types, 2,000 products (200 per type) and 20,000 stock movements (10 per product), generated without `random()`. `PerfProfileSeedTest` pins the counts and three control sums.
- **Application:** the light mode's jar and JVM flags (`-XX:+UseSerialGC -Xmx320m` and the rest), profiles `dev,leve,postgres,perf`, PostgreSQL 18.6 in a container on the same machine, connection pool of 5. The authorization service validates the token on every request and is part of the measurement.
- **Load:** k6 2.4.0, open model (`constant-arrival-rate`): one profit report every 10 seconds and two reports by type per second, for 5 minutes, after 60 seconds of warm-up that no threshold reads.
- **Objective:** p95 under 500 ms and under 1% of errors for each report, and no dropped iteration. These are the thresholds of the k6 script; a run that misses one exits with 99.
- **Query count:** from a separate start of the application (`perf.sh app --calibrate`), which samples every trace and logs Hibernate's session metrics. Counting changes the timing, so the timed runs do not count.
- **Machine:** Intel Core i5-4430 (4 cores), WSL 2 VM with 6 GB, JDK 27.0.1. The Windows host had between 0.6 and 2.5 GB of free memory during the runs.

## Baseline

### Queries per request

Both sources agree. Hibernate logged the same count in three requests of each report; the trace column is one of those requests:

| Report | Statements (Hibernate session metrics) | `query` spans in the trace (Tempo) | Formula |
|---|---|---|---|
| Profit by product | 4,011 | 4,011 | 1 + 2 × 2,000 + 10 |
| Products by type (200 products) | 202 | 202 | 2 + 200 |

The span counts are in [baseline/trace-span-counts.json](baseline/trace-span-counts.json). Each trace also holds one `result-set` span per statement, so the profit report's trace has 8,030 spans.

Each statement is cheap. PostgreSQL executes one of the sums in 0.1 to 0.25 ms through the index on `produto_id`, and 4,000 of them in a row take 0.72 ms each from inside the database container, round trip included. The cost is the number of round trips, each with its share of the repository proxy, the observation and the JDBC driver. The flight recording shows no hot method: the busiest one has 4% of the samples.

### Latency under load

Three runs, each on an application that had just started. Times in milliseconds.

| Report | Run | Requests | Requests/s | Median | p95 | p99 | Max | Errors | Objective (p95 < 500) |
|---|---|---|---|---|---|---|---|---|---|
| Profit by product | 1 | 30 | 0.1 | 3,122 | 6,338 | 7,581 | 7,609 | 0% | missed |
| | 2 | 30 | 0.1 | 3,173 | 8,330 | 8,788 | 8,792 | 0% | missed |
| | 3 | 31 | 0.1 | 4,189 | 7,139 | 9,216 | 10,024 | 0% | missed |
| Products by type | 1 | 601 | 2.0 | 173 | 390 | 502 | 720 | 0% | met |
| | 2 | 601 | 2.0 | 180 | 547 | 946 | 2,024 | 0% | missed |
| | 3 | 601 | 2.0 | 207 | 530 | 712 | 1,392 | 0% | missed |

No run dropped an iteration. Every run exited with 99, as intended: the profit report misses the objective by more than ten times. The k6 summaries are in [baseline/](baseline/) (`k6-summary-run1.json` to `run3`).

**The number to beat:** the profit report answers in 3 to 4 seconds at the median and 6 to 8 seconds at p95, with 4,011 statements; the report by type sits at the edge of the objective, with a p95 between 390 and 550 ms and 202 statements.

| | Before | After |
|---|---|---|
| Profit by product: statements | 4,011 | |
| Profit by product: p95 | 6,338 to 8,330 ms | |
| Products by type: statements | 202 | |
| Products by type: p95 | 390 to 547 ms | |

## Reproduce it

From the repository root, with the stack of [load/README.md](../../load/README.md) up (`perf-db`, the authorization service and `./load/perf.sh app`):

```bash
docker compose -f load/docker-compose.yml --profile run run --rm k6
```

The summary lands in `load/results/summary.json` and the flight recording in `load/results/baseline.jfr` when `./load/perf.sh stop` ends the JVM. The recordings of these three runs were not committed (about 19 MB of binary each).

## Limits

- **Run-to-run spread.** The medians of the first two runs differ by 2 to 4%, but the p95 moved by 31% (profit) and 40% (by type) between runs 1 and 2. With one profit report every 10 seconds a run has 30 or 31 samples of it, so its p95 is interpolated between the second and third slowest requests. Compare a change against the range of the three runs, not against one of them.
- **One machine, loopback.** k6, the application, both databases and the observability stack share four cores and a host that was short of memory. The numbers compare two versions of the code on this machine; they are not a latency anyone would see in production.
- **Light mode.** A 320 MB heap, the serial collector and no AOT cache. Garbage collection is not the tail: 440 collections in run 1, 7 ms on average, 221 ms at most.
- **Recording on.** The timed runs carry the flight recorder with `settings=profile` and trace sampling at 5%.
- **A request alone is not faster than the median.** Right after start, a single profit report took 7 to 11 seconds; the warm-up exists because of that.
- **No trace screenshot yet.** The span counts come from the Tempo API. A picture of the trace in Grafana is still to be added.
