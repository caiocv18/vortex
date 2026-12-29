#!/bin/bash
# One database and one owner per service, and the read-only role of the stock chat.
#
# The PostgreSQL image runs this file once, when the data directory is empty. On a database that already exists, run it
# by hand after changing a password or this file. It creates only what is missing, and sets every password and the
# settings of the chat again:
#   docker compose exec db /docker-entrypoint-initdb.d/10-databases.sh
#
# Inside the container the superuser connects through the Unix socket, without a password. The passwords come from the
# container's environment (compose.yml) through \getenv, so they never show up in a process list.
set -euo pipefail

: "${VORTEX_AUTH_DB_PASSWORD:?}" "${VORTEX_DB_PASSWORD:?}" "${ALERTING_DB_PASSWORD:?}"
: "${TURNWARD_DB_PASSWORD:?}" "${VORTEX_CHAT_DB_PASSWORD:?}"

psql --no-psqlrc --quiet --set ON_ERROR_STOP=1 --username "${POSTGRES_USER:-postgres}" --dbname postgres <<'SQL'
-- The server logs a statement that fails, and here it could hold a password
SET log_min_error_statement = panic;

\getenv auth_password VORTEX_AUTH_DB_PASSWORD
\getenv app_password VORTEX_DB_PASSWORD
\getenv alerting_password ALERTING_DB_PASSWORD
\getenv turnward_password TURNWARD_DB_PASSWORD
\getenv chat_password VORTEX_CHAT_DB_PASSWORD

SELECT format('CREATE ROLE %I LOGIN', name)
FROM unnest(ARRAY['vortex_auth', 'vortex', 'vortex_alertas', 'turnward', 'vortex_chat_ro']) AS name
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = name)
\gexec

ALTER ROLE vortex_auth PASSWORD :'auth_password';
ALTER ROLE vortex PASSWORD :'app_password';
ALTER ROLE vortex_alertas PASSWORD :'alerting_password';
ALTER ROLE turnward PASSWORD :'turnward_password';
ALTER ROLE vortex_chat_ro PASSWORD :'chat_password';

-- Each database has the name of its owner. Flyway never creates a database (ADR 0003)
SELECT format('CREATE DATABASE %I OWNER %I', name, name)
FROM unnest(ARRAY['vortex_auth', 'vortex', 'vortex_alertas', 'turnward']) AS name
WHERE NOT EXISTS (SELECT FROM pg_database WHERE datname = name)
\gexec

-- Every role may connect to every database by default, the two that come with the server included, and create temporary
-- tables in most of them
REVOKE ALL ON DATABASE postgres, template1, vortex_auth, vortex, vortex_alertas, turnward FROM PUBLIC;

-- The chat reads the database of the application service. It has no privilege on any table: the migrations of that
-- service grant SELECT on the views it may read. The missing privilege is what keeps the role from writing.
--
-- The first two settings only stop mistakes and slow queries. PostgreSQL lets every role change its own password and
-- settings, for one session or for good (ALTER ROLE), and has no privilege to take that away. So the chat has to send
-- both when it connects, which wins over what is stored here, and RESET ALL throws away whatever the role stored. The
-- third setting takes a superuser to change: a large sort or join spills into files, on the volume that also holds the
-- accounts
GRANT CONNECT ON DATABASE vortex TO vortex_chat_ro;
BEGIN;
ALTER ROLE vortex_chat_ro RESET ALL;
ALTER ROLE vortex_chat_ro IN DATABASE vortex RESET ALL;
ALTER ROLE vortex_chat_ro SET default_transaction_read_only = on;
ALTER ROLE vortex_chat_ro SET statement_timeout = '2s';
ALTER ROLE vortex_chat_ro SET temp_file_limit = '64MB';
COMMIT;

-- Functions that write and that every role may call in a plain SELECT: a large object, a message in the write-ahead log
-- and a notification, which goes into a queue on the same volume. No service uses them. The NOTIFY command has no
-- privilege of its own, so it stays open
\connect vortex
REVOKE EXECUTE ON FUNCTION lo_creat(integer), lo_create(oid), lo_from_bytea(oid, bytea), pg_notify(text, text),
  pg_logical_emit_message(boolean, text, text, boolean), pg_logical_emit_message(boolean, text, bytea, boolean)
  FROM PUBLIC;

-- Only a superuser can create the extension, so the migrations of Turnward find it ready
\connect turnward
CREATE EXTENSION IF NOT EXISTS vector;
SQL
