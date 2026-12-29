# The N+1 queries of the reports: before and after

The two report endpoints used to run one query per product. This page records how much that cost, measured on 2026-12-01 on commit `e0dafc7` plus the load test itself (the baseline), and the same measurement on 2026-12-02 after each report became one projection query (commit `ff341ab`, see [After the projection](#after-the-projection)). [The paged movement list](#the-paged-movement-list) has numbers of its own, from 2026-12-29.

## What the code did

Until `ff341ab`, `RelatorioService` built both reports in a loop over the products:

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

## After the projection

Each report is now one JPQL constructor projection in `ProdutoRepository`: the products `LEFT JOIN` their `SAIDA` movements, grouped by product and ordered by id. The `SAIDA` filter sits in the `ON` clause, so a product that never sold still comes out with zero. The report by type adds one `existsById` on the product type, which keeps its 404. Only columns are selected, so the eager `@ManyToOne` of `Produto` loads nothing more. The paged product and movement lists already fetched their `@ManyToOne` with an `@EntityGraph`, so nothing changed there.

| Report | Queries for N products of T product types |
|---|---|
| Profit by product | **1** |
| Products by type | **2** (the type, then the projection) |

### Same answer

- **API:** the 11 responses (the profit report and the report by type for each of the 10 types) are byte-identical before and after on the perf seed; hashes in [after/relatorios-diff.txt](after/relatorios-diff.txt). Since 2026-12-22 the profit report has one more field, `receitaTotal`, so its hash no longer matches.
- **Test:** `RelatorioServiceQueryCountTest` (PostgreSQL in Testcontainers, perf seed) compares all 2,000 profit rows and the 200 rows of one type against plain SQL with one subquery per product, the shape of the old queries, and checks that a product without sales reports `0`. A deliberate break (`SAIDA` replaced by `ENTRADA` in the join) turns it red.

### Queries per request

The same test pins the counts with Hibernate's statistics: exactly 1 and exactly 2. Against the old code it failed with 4,011 and 202. In the application, `perf.sh app --calibrate` logged the same in 3 profit requests and 30 by type; the counts are in [after/statement-counts.json](after/statement-counts.json). The single profit statement executes in 16 to 24 ms.

### Latency under load

Same scenario, machine and procedure as the baseline. Times in milliseconds.

| Report | Run | Requests | Requests/s | Median | p95 | p99 | Max | Errors | Objective (p95 < 500) |
|---|---|---|---|---|---|---|---|---|---|
| Profit by product | 1 | 31 | 0.1 | 54 | 92 | 166 | 196 | 0% | met |
| | 2 | 31 | 0.1 | 47 | 234 | 460 | 535 | 0% | met |
| | 3 | 31 | 0.1 | 43 | 102 | 369 | 477 | 0% | met |
| Products by type | 1 | 600 | 2.0 | 25 | 56 | 148 | 292 | 0% | met |
| | 2 | 600 | 2.0 | 23 | 95 | 3,297 | 5,777 | 0% | met |
| | 3 | 601 | 2.0 | 21 | 35 | 63 | 439 | 0% | met |

Runs 1 and 3 met every threshold and exited with 0. Run 2 met both p95 and error objectives but exited with 99 because one iteration of the report by type was dropped, during a stall of almost 6 seconds that also explains its p99. The flight recording rules out garbage collection (248 ms at most in that run); the Windows host had 1.1 GB free at the time. The k6 summaries are in [after/](after/).

| | Before | After |
|---|---|---|
| Profit by product: statements | 4,011 | 1 |
| Profit by product: median | 3,122 to 4,189 ms | 43 to 54 ms |
| Profit by product: p95 | 6,338 to 8,330 ms | 92 to 234 ms |
| Products by type: statements | 202 | 2 |
| Products by type: median | 173 to 207 ms | 21 to 25 ms |
| Products by type: p95 | 390 to 547 ms | 35 to 95 ms |

## The paged movement list

`GET /api/movimentos` answers one page at a time and fetches the product and its type with an `@EntityGraph`. Until 2026-12-29 this page only said so; these are the numbers, measured on commit `65965d3` plus the k6 script of this section, `load/k6/movimentos.js`.

**There is no "before".** The list became paged on 2026-11-20 (`69b45c1`) and the seed of 20,000 movements arrived on 2026-12-01 (`572396e`), so no commit has both the seed and the old list. The numbers below are a reference for the next change, not an improvement.

The procedure is the one of [How it was measured](#how-it-was-measured), with these differences:

- **Load:** the first page at `size=20`, the default, and at `size=100`, the largest the API serves, each at two requests per second for 5 minutes after the 60 seconds of warm-up. Each size has the objective of the reports as its own thresholds. Before the load, the script stops if a page comes back with fewer rows than it asked for.
- **Data:** a new `perf-db`, with the migrations V1 to V6 and the same V1000 seed.
- **Around the application:** the authorization service ran the same jar and JVM flags on a throwaway PostgreSQL kept in memory, without the launcher. The observability stack was off, so the application's OTLP exports failed on a closed port.
- **Machine:** the same, with no other job in its queue and 5.8 to 6.1 GB free on the Windows host.

### Queries per request

Three requests of each size under `perf.sh app --calibrate`, after ten of warm-up:

| Page | Statements (Hibernate session metrics) | Rows | Response |
|---|---|---|---|
| `size=20` | 2, 2, 2 | 20 of 20,000 | 3.7 kB |
| `size=100` | 2, 2, 2 | 100 of 20,000 | 18 kB |

The first statement brings the page, the product and the product type in one `SELECT` with two joins; the second is the `COUNT` behind `totalElements`. An N+1 would add a statement per product on the page; here the count is the same for 20 and for 100 rows.

### Latency under load

Three runs, each on an application that had just started. Times in milliseconds.

| Page | Run | Requests | Requests/s | Median | p95 | p99 | Max | Errors | Objective (p95 < 500) |
|---|---|---|---|---|---|---|---|---|---|
| `size=20` | 1 | 601 | 2.0 | 46 | 103 | 209 | 569 | 0% | met |
| | 2 | 601 | 2.0 | 34 | 58 | 100 | 212 | 0% | met |
| | 3 | 601 | 2.0 | 35 | 80 | 117 | 768 | 0% | met |
| `size=100` | 1 | 600 | 2.0 | 47 | 106 | 174 | 572 | 0% | met |
| | 2 | 600 | 2.0 | 36 | 59 | 88 | 212 | 0% | met |
| | 3 | 601 | 2.0 | 36 | 76 | 127 | 744 | 0% | met |

The three runs dropped no iteration, met every threshold and exited with 0. The k6 summaries are in [after/](after/) (`k6-movimentos-run1.json` to `run3`). With the limit lowered to 1 ms the same script exits with 99, so the thresholds are enforced.

- **The page size barely matters.** Five times the rows cost less than 2 ms at the median. No index covers `data_movimento`, so for either size PostgreSQL reads and joins the 20,000 movements and keeps the newest in a top-N sort. That part grows with the table, not with the page.
- **That query is roughly half of the median request.** `EXPLAIN ANALYZE` of the statement Hibernate sends took 18 to 22 ms, in eight executions of each size over two sessions, with no load on the application. An earlier reading, a single execution of an equivalent statement for each size, gave 50 and 61 ms while another program was using four threads of the CPU on the Windows host. Repeated five times next to Hibernate's on the quiet machine, that statement took 18 to 21 ms.
- **One more run was discarded.** An Airflow stack was running one DAG after another on the machine during it (71% of the CPU in use on average, against 13 to 23% in the three runs above), and `size=100` missed the objective with a p95 of 513 ms. It was repeated because it measured that load too, and it shows how little of the margin survives on a busy machine.

Every consumer already reads the paged shape: the front uses the generated client, `data/scripts/seed-api.sh` and the client of `data/common` read `content`, and the MCP tool `listar_movimentos` calls the service and returns an envelope of its own.

## Reproduce it

From the repository root, with the stack of [load/README.md](../../load/README.md) up (`perf-db`, the authorization service and `./load/perf.sh app`):

```bash
docker compose -f load/docker-compose.yml --profile run run --rm k6
```

and for the movement list:

```bash
K6_SCRIPT=movimentos.js docker compose -f load/docker-compose.yml --profile run run --rm k6
```

The summary lands in `load/results/summary.json` and the flight recording in `load/results/baseline.jfr` when `./load/perf.sh stop` ends the JVM; both are overwritten by the next run, so rename them before it. The baseline is reproduced from `e0dafc7` (or any commit before `ff341ab`) and the after from `ff341ab` on: the launcher rebuilds the jar of the checked-out commit. The recordings of the six report runs were not committed (about 19 MB of binary each).

The statement counts of the reports need no stack:

```bash
cd backend/vortex-application-service && ./mvnw test -Dtest=RelatorioServiceQueryCountTest
```

## Limits

- **Run-to-run spread.** The medians of the first two runs differ by 2 to 4%, but the p95 moved by 31% (profit) and 40% (by type) between runs 1 and 2. With one profit report every 10 seconds a run has 30 or 31 samples of it, so its p95 is interpolated between the second and third slowest requests. Compare a change against the range of the three runs, not against one of them. After the projection the spread is wider in relative terms (profit p95 from 92 to 234 ms), because a host stall of a few hundred milliseconds now weighs as much as the request itself; the gap between the two ranges is still more than twenty times.
- **One machine, loopback.** k6, the application, both databases and the observability stack share four cores and a host that was short of memory. The numbers compare two versions of the code on this machine; they are not a latency anyone would see in production.
- **Light mode.** A 320 MB heap, the serial collector and no AOT cache. Garbage collection is not the tail: 440 collections in run 1, 7 ms on average, 221 ms at most.
- **Recording on.** The timed runs carry the flight recorder with `settings=profile` and trace sampling at 5%.
- **A request alone is not faster than the median.** Right after start, a single profit report took 7 to 11 seconds; the warm-up exists because of that.
- **No trace screenshot yet.** The span counts come from the Tempo API. A picture of the trace in Grafana is still to be added.
