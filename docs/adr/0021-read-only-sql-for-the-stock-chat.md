# 21. Read-only SQL for the stock chat

- **Status:** Accepted
- **Date:** 2026-12-28

## Context

The application service will answer questions about the stock in plain language: a language model writes a query, the service runs it and the model explains the rows. A model writes whatever the person who asks can talk it into, and so does a product description that carries instructions. The SQL it returns is untrusted input, and it has to reach a real database.

This record covers the locks only. The model, the route and the screen come later and rely on them.

Facts that shaped this decision, as of 2026-12-29:

- `set_config('default_transaction_read_only', 'off', false)` and `pg_sleep(5)` are plain `SELECT` statements over no table at all. A check on the kind of statement and on the tables lets both through.
- `default_transaction_read_only` and `statement_timeout`, set on a role, are defaults. The session can change them.
- With the read-only default turned off, `SELECT lo_from_bytea(0, '...')` stores a large object. It writes to the database without touching a table, and every role may call it.
- PostgreSQL calls functions without parentheses: `current_user` is one, and `m.row_to_json` calls `row_to_json(m)` when `m` has no column of that name.
- A `LIMIT` counts rows, not bytes. `'1e131000'::numeric` is a number of 131,001 digits, and `x * x` in a chain of `WITH` items doubles the digits at each step. Measured with PostgreSQL 18.6 on the development machine, two seconds are enough to send 98 to 177 MB of such a result, to a service with a heap of 320 MB and two connections for the chat.
- In the PostgreSQL JDBC driver, what is in the URL wins over the user, the password and the properties given to the pool. And `setReadOnly(true)` on a connection in autocommit mode sends nothing to the server.
- The application's user owns its schema and runs Flyway. In the cloud it cannot create roles, and `CREATEROLE` would be a new power for the credential most exposed.
- H2 (development) and Oracle (the Docker production stack) have neither the views nor the role.

## Decision

Two independent locks. A query goes through both.

**1. The guard, before the database.** `SqlGuard` parses the text with JSqlParser and accepts one `SELECT` over three views.

- Everything is a list of what is allowed: the views and their columns, 19 functions, the operators, the types of a cast and the literals. Anything else is refused with the reason, so that whoever wrote the query can fix it.
- The text sent to the database is not the text received. `EscritorDeConsulta` writes it again from the pieces it recognized, with table and column names resolved in the scope where they appear. If what it wrote differs from what the parser read, the query has a clause the guard does not know (`INTO`, `FOR UPDATE`, `LATERAL`, `FETCH`) and is refused, never silently dropped.
- Comments, backslashes, quoted names and names with a schema are refused. A backslash is where the parser and PostgreSQL could disagree about the end of a string.
- The result has a `LIMIT` of at most 100. That limits rows; the connection limits bytes (below). String concatenation (`||`) is still off the list: a chain of `WITH` items that each double a text reaches 1 GB per value in the database's memory, while a number stops at the 131,072 digits its type holds before the decimal point.

**2. The role and its connection.** The query runs as `vortex_chat_ro`, on its own pool of two connections.

- `V7__create_chat_views.sql` creates `v_saldo_produto`, `v_movimentos` and `v_lucro_produto`. A view runs with the rights of its owner, so the role reads the views and has no privilege on any table. `v_lucro_produto` returns the numbers of `GET /api/relatorios/lucro-por-produto`.
- The role is created outside Flyway, by the administrator of the database, because of `CREATEROLE` and because a password does not belong in a migration.
- The `afterMigrate__grant_chat_views.sql` callback grants `SELECT` on the three views, only if the role exists. It runs at the end of every `migrate`, so on every boot, repeats without effect and is not in the schema history. A role created after the migration gets its grant on the next boot.
- Each connection sets the read-only default and the two-second `statement_timeout` when it opens. The administrator sets both on the role too, but the lock does not depend on that: a forgotten `ALTER ROLE` gives no error anywhere.
- Each connection refuses a result over 1 MB (the driver's `maxResultBuffer`, checked before a row is read into memory). A hundred rows with every column of the three views stay under half of that. A connection that returned any error leaves the pool, which opens another: the driver starts its count again only after a query that ends well, so the rows of one that failed halfway would weigh on the next question, maybe from somebody else.
- The boot asks the database who connected and stops if it is not `vortex_chat_ro`. The pool uses the application's URL, and a user and password in that URL would win over the role's: the chat would read every table, as their owner.

**Neither is enough alone.**

| | Only the guard | Only the role and its connection |
|---|---|---|
| A mistake in the guard or in the parser | Reaches every table, with the application's own rights | Reads the three views, and the system catalogs that any role can read |
| `UPDATE produto ...` | Refused | Refused: permission denied, even after `set_config` turns the read-only default off |
| A slow query over the views, such as a cross join | Runs until it ends | Canceled after two seconds |
| `set_config('statement_timeout', '0', false)`, then `pg_sleep(3600)` | Refused | Runs, and holds one of the two connections |
| `lo_from_bytea` after `set_config` | Refused | Writes a large object |
| A result of a million rows | At most 100 | Refused past 1 MB |
| A hundred rows of numbers with a hundred thousand digits | Loaded into the memory of the service | Refused past 1 MB |

**Off by default.** `vortex.chat.enabled=false` in every profile, and with it off there is no bean, no connection and no password to configure. It turns on with `VORTEX_CHAT_ENABLED=true` in the `postgres` profile only; elsewhere the key does nothing. `VORTEX_CHAT_DB_PASSWORD` has no default. Without it, with a wrong one, or with a role that does not exist, the boot stops. In production a weak one stops the boot too, by the rule that already applies to the application's own password.

The second `DataSource` is declared with `defaultCandidate = false`, so JPA, Flyway and `JdbcTemplate` keep the main one. Spring Boot's `db` health contributor ignores that attribute and would group the two, so the chat's configuration declares that contributor itself, for the main one alone.

JPA also keeps the way it reads its queries. Spring Data JPA switches the native queries of every repository to JSqlParser as soon as the library is on the classpath, with the chat off too. `JpaRepositoriesConfig` declares the repositories with the reader they had, so an update of the library made for the chat does not reach them.

### Creating the role on a database that already exists

As the administrator of the database (a superuser, or a role with `CREATEROLE`), in `psql`. `\password` asks for the password and sends it already hashed, so it stays out of the history and of the server's log.

```sql
CREATE ROLE vortex_chat_ro LOGIN;
\password vortex_chat_ro
ALTER ROLE vortex_chat_ro SET default_transaction_read_only = on;
ALTER ROLE vortex_chat_ro SET statement_timeout = '2s';
```

The application sets the last two on its own connections anyway. On the role they also hold for whoever uses its password elsewhere.

Then start the application with `VORTEX_CHAT_ENABLED=true` and `VORTEX_CHAT_DB_PASSWORD`. That boot grants the views.

If `CONNECT` on the database was revoked from `PUBLIC`, add `GRANT CONNECT ON DATABASE vortex TO vortex_chat_ro;`.

## Alternatives considered

- **Only the role.** It is the lock that holds against writes to the tables, and the only one if the parser has a bug. It does not stop a session from lifting its own time limit, as the table above shows.
- **Only the guard, on the application's own connection.** One parser bug away from every table.
- **A list of forbidden words or functions.** PostgreSQL has thousands of functions in `pg_catalog`, and each version adds more. The list would always miss one.
- **Checking the parsed query and sending the original text.** Less code. It trusts that the parser and PostgreSQL read the same text the same way. JSqlParser 5.4 shows why not: its `parse` returns the first statement of `SELECT ...; DELETE ...` and says nothing about the second. The guard uses `parseStatements` and requires exactly one.
- **A precision required in every `numeric` cast, or no `*`, instead of a limit in bytes.** `AVG(x)::numeric` is the usual way to round in PostgreSQL, and a model writes it often. A long literal multiplied by itself needs no cast. The limit in bytes covers these two and the next one.
- **Accepting JSqlParser as the reader of the native queries of JPA.** It is what Spring Data recommends for complex ones. The application has a single native query that goes through it, a simple one, and a query that the library cannot read stops the boot.
- **Ready-made queries, chosen by the model.** Safer, and the MCP server already does it ([ADR 0015](0015-read-only-mcp-server-in-the-application-service.md)). It answers only what someone foresaw.
- **`CREATEROLE` for the application's user, and the role in a migration.** One step less for whoever operates the database, for a permanent power that is needed once, and a password in the repository.
- **The grants in V7.** A versioned migration runs once. On a database migrated before the role exists, the grant would never come.
- **`security_invoker` views.** The role would need `SELECT` on the tables, which is what it must not have.

## Consequences

- JSqlParser 5.4 is a new runtime dependency (2 MB, no dependencies of its own), under LGPL 2.1 or Apache 2.0; the project uses it under Apache 2.0. If an update prints a query in another way, the guard refuses it and `SqlGuardTest` fails: the error is on the safe side.
- The guard refuses valid SQL: window functions, `FILTER`, `string_agg`, `AT TIME ZONE`, accented or quoted aliases. Each is a new entry in a list or a new case in the writer, to be added when a real question needs it, with its test.
- A column added to a view goes into `SqlGuard.VIEWS` too; `ChatSomenteLeituraPostgresIntegrationTest` compares the two. A migration that changes the type of a column used by a view has to drop and create the view.
- The report's calculation now exists twice, in `ProdutoRepository.lucroPorProduto` and in `v_lucro_produto`. The same test compares the two.
- Anyone who may ask the chat sees every product, movement and profit. That is what `VIEWER` already reads through the API, and the route will need the same `@CanRead`.
- The two locks limit one query, not how many. The route will need its own rate limit.
- An answer over 1 MB or slower than two seconds comes out of `ConsultaSomenteLeitura` as a `DataAccessException`, not as a refusal of the guard. The route has to turn it into an answer.
- `JpaRepositoriesConfig` has an `@EnableJpaRepositories`, so Spring Boot's own configuration of the repositories backs off, and the `spring.data.jpa.repositories.*` keys have no effect. The application sets none of them.
- An `afterMigrate` callback is right here and wrong for the demo data ([ADR 0003](0003-postgres-with-flyway-for-the-cloud.md)). Repeating a grant changes nothing, and repeating the seed brought back rows that a visitor had deleted.

## References

- `backend/vortex-application-service/.../chat/`: `SqlGuard`, `EscritorDeConsulta`, `ConsultaSomenteLeitura`, `ChatDataSourceConfig`
- `backend/vortex-application-service/.../config/JpaRepositoriesConfig.java`
- `backend/vortex-application-service/src/main/resources/db/migration/postgres/`: `V7__create_chat_views.sql`, `afterMigrate__grant_chat_views.sql`
- PostgreSQL 18 documentation, "CREATE ROLE", "Rules and Privileges", "Client Connection Defaults", "Numeric Types" and "Using Composite Types in Queries"
- PostgreSQL JDBC driver documentation, "Connection Parameters" (`maxResultBuffer`, `readOnlyMode`)
- Spring Data JPA reference, "Query Introspection and Rewriting"
- Flyway documentation, "Callback Events"
- Spring Boot 4.2 reference, "Configure Two DataSources"
- [JSqlParser 5.4](https://github.com/JSQLParser/JSqlParser)
