# Security alert triage

Every code scanning alert (CodeQL and Trivy) and every Dependabot alert ends up here, with the reason and what would reopen it: fixed, dismissed or, while the fix waits for a new base image, left open with the risk accepted and a review date. A dismissal is never the answer to an alert that still has an open instance on `master` for a reason other than the one written below.

## v0.1.1 (2026-11-14)

Release [v0.1.0](https://github.com/caiocv18/vortex/releases/tag/v0.1.0) shipped with 16 open alerts. Version 0.1.1 fixes 12 of them and dismisses 4.

### Code scanning

| Alert | Tool | Rule or advisory | Where | Decision | Reason | Reopen when |
|---|---|---|---|---|---|---|
| #13 | CodeQL | `java/spring-disabled-csrf-protection` | `backend/vortex-application-service/.../SecurityConfig.java:43` | Dismissed: false positive | The API is stateless (`SessionCreationPolicy.STATELESS`) and reads credentials only from the `Authorization: Bearer` header. The application service neither sets nor reads a cookie, and both front ends send requests with `withCredentials: false`. CSRF needs a credential that the browser attaches on its own, and there is none. As defense in depth, since 0.1.1 the app's CORS never allows credentials (`CorsConfig`, proved by `CloudProfileSecurityIntegrationTest.corsNeverAllowsCredentials`) | The application service reads any credential from a cookie or a session, or its CORS allows credentials |
| #8, #9, #10 | CodeQL | `js/clear-text-storage-of-sensitive-data` | `frontend/vortex-application-service/src/stores/auth.ts:206`, `211`, `216` | Dismissed: won't fix | Accepted risk, described below. The same risk exists in the login app, which CodeQL does not flag | The fix below is scheduled, or the access token lifetime grows |
| #11, #12 | CodeQL | `js/insecure-randomness` | `frontend/vortex-application-service/e2e/auth.setup.ts:33`, `36` | Fixed | The throwaway test user's id, which is also part of its password, now comes from `randomUUID()` of `node:crypto` instead of `Math.random()` | |
| #2, #3, #4, #5 | Trivy | CVE-2026-63337, CVE-2026-69219, CVE-2026-69220, CVE-2026-75516 | `com.rabbitmq:amqp-client` 5.30.0 in the app image | Fixed | `rabbit-amqp-client.version` set to 5.37.1 in the app `pom.xml`, above the 5.30.0 that Spring Boot 4.1.2 manages. Since Spring Boot 4.2.0 the parent manages 5.37.1 itself and the pin is gone | |
| #6, #7 | Trivy | CVE-2026-108106, CVE-2026-93451 | `org.xerial.snappy:snappy-java` 1.1.10.7 in the app image | Fixed | Pinned to 1.1.10.11 in `<dependencyManagement>`, the version Kafka 4.3.2 already uses | |
| #1 | Trivy | CVE-2026-106451 | `at.yawk.lz4:lz4-java` 1.11.2 in the app image | Fixed | Pinned to 1.11.4 in `<dependencyManagement>`, the version Kafka 4.3.2 already uses | |

The Trivy findings come from jars that the Spring Boot parent manages (`amqp-client`) or that `kafka-clients` 4.2.2 brings in (`snappy-java`, `lz4-java`). The dependency graph read the poms statically at the time and never saw them, so they raised no Dependabot alert (since 2026-12-28 it receives the resolved tree: [ADR 0005](../adr/0005-master-ruleset-dependabot-and-immutable-releases.md), amendment). RabbitMQ and Kafka are only enabled in the `rabbitmq` and `kafka` profiles, which the cloud deployment does not use, but the jars ship in the image, so they are fixed rather than dismissed.

### Dependabot

| Alert | Package | Advisory | Manifest | Decision | Reason |
|---|---|---|---|---|---|
| 3 | `minimatch` 10.2.6 | GHSA-g3hv-75wg-m249 | `frontend/vortex-application-service` | Fixed | `eslint` 10.15.0 and a scoped override `"minimatch@>=7.0.0 <11.0.8": "^11.0.8"` |
| 6 | `minimatch` 10.2.6 | GHSA-g3hv-75wg-m249 | `frontend/vortex-authorization-service` | Fixed | Same as alert 3 |
| 4 | `basic-ftp` 5.3.1 | GHSA-5pm8-86m8-9m6r | `frontend/vortex-application-service` | Fixed | Scoped override `"basic-ftp@<6.2.6": "^6.2.6"` |

All three are development dependencies. Dependabot could not open the fix itself: every patched version is a new major outside the range its parents declare (`@typescript-eslint/typescript-estree`, `glob` and `editorconfig` for `minimatch`; `get-uri` under `@openapitools/openapi-generator-cli` for `basic-ftp`), so its security update would have downgraded the parents. The overrides use a version range as the key, so they only replace the vulnerable range and leave other majors alone. `glob` 13 cannot run on `minimatch` 11 (it only treats a pattern part as magic when it is a `RegExp`, and `minimatch` 11 hands it a `Matcher`, so every wildcard would silently match nothing), so the inventory app also overrides `"glob@>=13 <14.0.6": "^14.0.6"` and moves `@openapitools/openapi-generator-cli` to 2.42.2, which already depends on `glob` 14. The key stops below 14.0.6 so that it also replaces the `glob` 14.0.4 that `@openapitools/openapi-generator-cli` pins exactly.

### Also fixed

Dependabot alerts 1 (`basic-ftp`, GHSA-c475-qrg2-pj4r), 2 (`glob`, GHSA-3g3m-2fjr-6pw4) and 5 (`basic-ftp`, GHSA-r4jh-29pc-gfqr) were auto-dismissed by GitHub's preset rule for development dependencies. The same overrides remove them from the lockfile.

The changes also close advisories that never showed up as alerts, either because the image scan reports only CRITICAL and HIGH or because they are published only in the package's own repository. Each fix goes past the first version that clears its alert, so it does not keep advisories the minimal fix would still carry:

- `amqp-client` 5.30.0: GHSA-qx7j-jv8m-fppr (medium, fixed in 5.31.0), GHSA-5m9f-rphj-c435 (medium) and GHSA-5xwg-cfvj-gff5 (low), both fixed in 5.33.0, and GHSA-h6w7-qmcm-q6xr, GHSA-7822-rcf6-97fx and GHSA-cqgh-8p3p-mx4m (medium, fixed in 5.35.0, 5.36.0 and 5.36.1). 5.34.0, the first version that clears the four HIGH ones, still has the last three.
- `minimatch`: GHSA-c859-jr93-m5j4 (medium, affects 7.4.0 to 11.0.7, so also the shipped 10.2.6; fixed in 11.0.8). Targeting 11.0.8 rather than 11.0.1, the first version that clears alerts 3 and 6, also keeps out GHSA-cf2h-pxjq-68xw (medium, 11.0.0 to 11.0.6) and GHSA-hqmv-qgp3-jx75 (medium, 11.0.3 to 11.0.7), which exist only in the 11.x line.
- `basic-ftp` 5.3.1: GHSA-5rfr-xx34-2xxv (medium, fixed in 6.2.2) and GHSA-2w5v-vj22-jp27 (medium, fixed in 6.2.6). 6.2.4, the first version that clears alert 4, still has the second.
- `glob`: GHSA-qxr8-q827-836c (low, affects 13.0.5 to 14.0.5, fixed in 14.0.6). Both the shipped 13.0.6 and the 14.0.4 that `@openapitools/openapi-generator-cli` 2.42.2 pins had it.

`npm audit` went from 18 findings to 0 in the inventory app and from 9 to 0 in the login app.

## 2026-12-22

### Dependabot

| Alert | Package | Advisory | Manifest | Decision | Reason |
|---|---|---|---|---|---|
| 7 to 49 | `pillow` 12.3.0 | 43 advisories, all fixed in 13.0.0 | `data/pipeline` | Fixed | `apache-beam[gcp]` 2.78.0, the first one that accepts Pillow 13, and `uv lock --upgrade-package pillow` |
| 50 to 53, 56, 57 | `cross-spawn` 7.0.6 | GHSA-ghv9-86vm-4v8m, GHSA-m6qr-m48x-3xhh and GHSA-w3gc-668g-rf8f, all fixed in 7.1.1 | both front ends | Fixed | 7.1.2 in the lockfiles, in the front-end pull request of the same day. Development dependency |
| 54, 55 | `minimatch` 11.0.8 | GHSA-3924-r96c-gp9w, fixed in 11.0.10 | both front ends | Fixed | 11.0.13 in the lockfiles, in the same pull request. Development dependency |
| 66 | `pillow` 13.0.0 | GHSA-rr9w-vmjp-9cg9 | `data/pipeline` | Dismissed: not used | Beam imports Pillow only in `apache_beam.ml` and its examples, and the pipeline opens no image. No fixed release yet. Reopen when the pipeline opens an image |
| 62, 63, 64, 65 | `orjson` 3.13.0 | GHSA-gxwc-9pfr-x84p, GHSA-xx49-6mph-j9xm, GHSA-8w9h-qcf8-jg86, GHSA-x24x-6cph-g679 | `data/pipeline` | Dismissed: not used | Beam calls orjson only in `BigQueryWrapper.insert_rows` (streaming inserts), and the pipeline writes with `FILE_LOADS`. No fixed release yet. Reopen when a write method changes |

Both packages are transitive, so the monthly version updates never move them: every Beam bump runs `uv lock --upgrade-package pillow --upgrade-package orjson`.

## 2026-12-28

### Code scanning

| Alert | Tool | Rule or advisory | Where | Decision | Reason | Reopen when |
|---|---|---|---|---|---|---|
| #64 | Trivy | CVE-2026-118028 | `org.apache.tomcat.embed:tomcat-embed-core` 11.0.27 in the app and alerting images | Fixed | Spring Boot 4.2.1, which manages Tomcat 11.0.30 (the fix is in 11.0.29). The flaw is in `RewriteValve`, where a rule with the `F`, `G` or `R` flag does not stop the processing. No service here uses that valve, but the jar ships in both images | |
| #18 | CodeQL | `java/spring-disabled-csrf-protection` | `backend/vortex-application-service/.../SecurityConfig.java:36` | False positive | The finding of #13 under a new number: the scan of 2026-11-20 closed one and opened the other, after a refactoring of the same method. The reason in the row of #13 still holds. The only credential added since then, the API key of the MCP server, also comes in a header (`X-API-Key`) that no browser attaches on its own | Same as #13 |
| #17 | Trivy | CVE-2026-102554 | `com.google.guava:guava` 33.6.0-jre in the auth image | Fixed | On 2026-12-22, by Quarkus 3.40.2, whose BOM manages 33.7.2-jre | |
| #19, #21, #23, #25, #27, #29, #39, #41, #43 | Trivy | CVE-2026-107494 | `openssl`, `libcrypto3` and `libssl3` 3.5.9-r1 in the three images | Open, risk accepted | A malicious QUIC peer makes OpenSSL's QUIC stack queue frames without a limit, until memory runs out. Nothing in the images speaks QUIC through OpenSSL: the JVM does TLS in its own code, and no service ships a native library that loads the system OpenSSL. OpenSSL rates it Low | A process in an image speaks QUIC through the system OpenSSL |
| #20, #22, #24, #26, #28, #30, #40, #42, #44 | Trivy | CVE-2026-124709 | Same packages and images | Open, risk accepted | Same component, server side: a client that opens and resets streams grows the memory of an OpenSSL QUIC server. No image runs one. OpenSSL rates it Low | Same as above |
| #46, #48, #50, #52, #54, #56, #58, #60, #62 | Trivy | CVE-2026-124747 | `busybox`, `busybox-binsh` and `ssl_client` 1.37.0-r31 in the three images | Open, risk accepted | A heap overflow in busybox's `wget` when it resumes an FTP download from a malicious server. The only `wget` calls are the health checks of the Compose files, plain HTTP to `127.0.0.1` with nothing to resume | Something in an image downloads over FTP |
| #31 to #38, #45 | Trivy | CVE-2026-140044 | Same packages and images | Open, risk accepted | The flaw is in the service script of `busybox-extras-openrc`, which starts busybox's `httpd` as root on `/`. The images have neither that package nor OpenRC. Trivy flags the three packages because Alpine builds them from the same source, `busybox` | An image installs `busybox-extras-openrc` |
| #47, #49, #51, #53, #55, #57, #59, #61, #63 | Trivy | CVE-2026-38754 | Same packages and images | Open, risk accepted | A heap overflow in `ifsbreakup()`, the word splitting of busybox's `ash`, by crafted input. The shell does split words here, once: the entry point is `sh -c "exec java $JAVA_OPTS ..."`. That text comes from whoever starts the container, `exec` then replaces the shell, and the health checks run a fixed command. No request data reaches a shell | A script in an image handles input that comes from outside |

The 45 Alpine alerts, #19 to #63, stay open on purpose until the base image moves. They are five CVEs, counted once per package and per image. The three images inherit the packages from `eclipse-temurin:27-jre-alpine`, published on 2026-11-20, before Alpine 3.24 had the fixes (`openssl` 3.5.10-r0 on 2026-12-01, `busybox` 1.37.0-r35 on 2026-12-17). Their runtime stages have no `RUN` step, which is what lets the arm64 build do without QEMU ([ADR 0004](../adr/0004-multi-arch-images-on-ghcr.md)), so there is no `apk upgrade` to add.

- **What closes them:** `eclipse-temurin:27-jre-alpine` republished with `busybox` 1.37.0-r35 and `openssl` 3.5.10-r0, or later. The Monday run of `images.yml` then rebuilds the images, and the scan closes the alerts.
- **Review on 2027-01-31:** if the base has not moved by then, switch to `eclipse-temurin:27-jre-ubi10-minimal`. The one published on 2026-12-18 has `openssl` 3.5.10-1.el10_3, the version Red Hat lists as the fix for both CVEs, and no busybox. It is about 55 MB larger to download, and its other packages have not been scanned here. The health check of the authorization service in `docker-compose.auth.yml` calls busybox's `wget`, as do those of the app in the Oracle Compose files. That base brings GNU `wget` instead, so prove these health checks in the same change.

### Dependabot

| Alert | Package | Advisory | Manifest | Decision | Reason |
|---|---|---|---|---|---|
| 58, 59 | `vite` 8.3.6 | GHSA-p4f5-76q4-ffq7, fixed in 8.3.7 | both front ends | Fixed | 8.4.4 in the lockfiles on 2026-12-21 ([#125](https://github.com/caiocv18/vortex/pull/125) and [#126](https://github.com/caiocv18/vortex/pull/126)). The flaw is in the development server, which no deployment runs |
| 60, 61 | `parse5` 8.1.0 | GHSA-wp8c-jm64-5g84, fixed in 8.1.1 | both front ends | Fixed | 8.1.1 in the lockfiles on 2026-12-22 ([#137](https://github.com/caiocv18/vortex/pull/137)). Development dependency |
| 67 | `postcss-selector-parser` 7.1.7 | GHSA-67xj-gfww-g738, fixed in 7.1.8 | `frontend/vortex-application-service` | Fixed | 7.2.1 in the lockfile ([#170](https://github.com/caiocv18/vortex/pull/170)). Development dependency, brought by `eslint-plugin-vue` |
| 68 | `io.jsonwebtoken:jjwt-impl` 0.13.0 | GHSA-j78m-9g88-c867 (CVE-2026-142242) | `backend/vortex-application-service` | Not used | The flaw is the decompression of an encrypted token (JWE) without a limit. The app only checks signatures: its one jjwt parser, in `AuthTokenVerifier`, has no decryption key, so it refuses a JWE while looking for one, before it decrypts or decompresses anything. `AuthTokenVerifierJweTest` proves that order with a valid compressed JWE. No fixed release yet. Reopen when someone gives a jjwt parser a `decryptWith` or a `keyLocator` |
| 69, 70, 71, 72 | `orjson` 3.13.0 | GHSA-xx49-6mph-j9xm, GHSA-gxwc-9pfr-x84p, GHSA-8w9h-qcf8-jg86, GHSA-x24x-6cph-g679 | `data/airflow` | Dismissed: not used | On 2026-12-24. The advisories of alerts 62 to 65 in the Airflow image, where orjson comes only with `apache-beam`. Since 2026-12-29 the DAG `vortex_events` runs Beam there, but it writes NDJSON files and never reaches `BigQueryWrapper.insert_rows`, the only code of Beam that calls orjson. No fixed release yet. Reopen when a DAG writes to BigQuery with streaming inserts, or imports orjson |
| 73 | `pillow` 13.0.0 | GHSA-rr9w-vmjp-9cg9 | `data/airflow` | Dismissed: not used | On 2026-12-24. The advisory of alert 66 in the Airflow image, where Pillow also comes only with `apache-beam`. Since 2026-12-29 the DAG `vortex_events` runs Beam there, without `apache_beam.ml` and its examples, the only code of Beam that imports Pillow. No DAG opens an image. No fixed release yet. Reopen when a DAG imports `apache_beam.ml` or opens an image |

## 2026-12-29

The first submission of the resolved Maven tree raised three alerts that the static reading of the poms had missed, all in libraries that come with the Quarkus platform.

### Dependabot

| Alert | Package | Advisory | Manifest | Decision | Reason |
|---|---|---|---|---|---|
| 76 | `io.opentelemetry:opentelemetry-api` 1.62.0 | GHSA-ccrj-gw8r-854m, fixed in 1.67.0 | `backend/vortex-authorization-service` | Dismissed: tolerable risk | The flaw was reachable. With `VORTEX_OTEL_ENABLED=true` the service reads the `tracestate` header of any request, before the sign-in: one request with 16 KB of spaces in it took 5.5 s, and four at the same time held `/q/health` for 8.3 s. `TracestateLimit`, added on this date, drops a `tracestate` over 512 characters before the library reads it, and the same two measurements became 0.02 s and 0.05 s. The version cannot move alone: the SDK 1.62.0 of the Quarkus platform needs `io.opentelemetry.api.internal.ConfigUtil`, which the fixed API no longer has, and the service does not start. Reopen if `TracestateLimit` is removed before the platform brings 1.67.0 or later |
| 74, 75 | `com.rabbitmq:amqp-client` 5.35.0 | GHSA-7822-rcf6-97fx, fixed in 5.36.0, and GHSA-cqgh-8p3p-mx4m, fixed in 5.36.1 | `backend/vortex-authorization-service` | Fixed | Pinned to 5.37.1, which the application service already has. Not reachable: both flaws are in RPC and JSON-RPC consumers, and this service only publishes to RabbitMQ, in the `rabbitmq` profile. The jar ships in the image all the same |

## Accepted risks

### Tokens in browser storage (alerts #8, #9, #10, #14, #15, #16 and #65)

The inventory app keeps the access token, the refresh token and the user profile in `localStorage`. The login app stores none of them: they pass through its memory on the way to the inventory app, and at startup it clears the two tokens that older versions stored. After sign-in, the login app (React) hands the session to the inventory app (Vue) in the URL fragment (`#authData=…`), which never reaches a server. That is the only form the inventory app accepts: tokens in the query (`?authData=`) or loose in the fragment (`#access_token=…`) are removed from the URL and never exchanged. The inventory app clears the fragment before the router starts, keeps only the refresh token, in memory, and exchanges it at `POST /api/auth/refresh`; what goes into its `localStorage` is the authorization service's answer, never the values in the URL. A crafted link therefore cannot plant an access token, a user profile or roles, and an unknown refresh token stores nothing (SonarCloud `tssecurity:S8475`, fixed). A link carrying another account's *valid* refresh token still signs the visitor into that account; closing that needs a `state` value checked on return, tracked with the cookie work below. Any script that runs on the inventory app's origin can read the stored tokens. On the login app's origin nothing is stored, but a script there can still catch both tokens while they pass through at sign-in.

CodeQL flags only the inventory app: its source heuristic matches the function name `postToAuthService`. Alerts #8 to #10 are the token refresh in `stores/auth.ts`; #14 to #16 are the hand-off exchange in `utils/authCallback.ts`, which writes the same three keys from the same service answer. #65 is #8 under a new number: on 2026-12-29 the refresh token rotation ([#193](https://github.com/caiocv18/vortex/pull/193)) changed the lines around that write, and CodeQL closed #8 and opened #65 in the same analysis. The decision is the same.

Why not now: the real fix spans the authorization service and both front ends (a refresh token cookie, an in-memory access token, CORS with credentials and CSRF protection for the refresh endpoint), which is a feature of its own, not a dependency bump.

What limits the risk today:

- the access token lives 15 minutes, and logout revokes the session on the server;
- the refresh token is rotated on every use, a rotated one that comes back ends the session, and the database holds only its SHA-256 ([ADR 0022](../adr/0022-refresh-token-rotation-and-reuse-detection.md));
- neither app loads third-party scripts;
- planned with the cloud hosting: a Content-Security-Policy with `script-src 'self'`, report-only first and enforced once the API is live.

Known gaps, tracked as work items:

- a session lives 7 days from the sign-in. A copied refresh token is only found out when both the user and the copy have renewed the session, and not when the second use comes within 10 seconds of the first;
- the authorization service's CORS answers its allowed origins with `Access-Control-Allow-Credentials: true`, the Quarkus default when `quarkus.http.cors.origins` is set. It has no effect while that service sets no cookie, and the cookie work below sets it on purpose.

Planned fix: refresh token in an `HttpOnly`, `Secure`, `SameSite` cookie scoped to the authorization API, access token in memory only. The refresh endpoint is in the authorization service (Quarkus), so it then needs its own CSRF protection there (`SameSite` plus an `Origin` check), which no CodeQL rule covers. Alerts #13 and #18 stay false positives as long as the application service reads credentials only from headers that no browser attaches on its own (`Authorization: Bearer` and `X-API-Key`).

## How alerts are handled

- **Fix** when an upgrade, a pin or a code change removes the finding without changing behaviour. Pins that exist only to close an alert carry a comment saying when to drop them (see the Governance section of `CLAUDE.md`).
- **Dismiss** only with a row in this file and a short comment on the alert pointing here. Reasons follow GitHub's lists: `false positive`, `won't fix` or `used in tests` for code scanning; `tolerable_risk`, `inaccurate`, `not_used` or `no_bandwidth` for Dependabot.
- **Leave open** only while the fix waits for a new base image and nothing here reaches the flaw. The row says `Open, risk accepted` and why, and its section must name what closes the alert and the date of the next review. Do not dismiss these: the scan closes them once the images are rebuilt on the fixed base.
- **New alerts** go through the same rules in the pull request that raises them, or right after the scheduled scan that finds them.
