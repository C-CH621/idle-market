#!/usr/bin/env bash
# Run inside the db container: docker compose exec -T db bash /project-db/init.sh
set -Eeuo pipefail
export LC_ALL=C

if [ "$(id -u)" = 0 ]; then
    exec runuser -u omm -- bash "$0" "$@"
fi
export GAUSSHOME="${GAUSSHOME:-/usr/local/opengauss}"
export PATH="$GAUSSHOME/bin:$PATH"
export LD_LIBRARY_PATH="$GAUSSHOME/lib:${LD_LIBRARY_PATH:-}"
DB_NAME="${GS_DB:-postgres}"
DB_PORT="${GS_PORT:-5432}"
[[ "$DB_NAME" = postgres ]] || { echo 'Only the dedicated postgres database is supported.' >&2; exit 2; }
[[ "$DB_PORT" =~ ^[0-9]+$ ]] || exit 2
for name in IDENTITY_DB_PASSWORD TRADE_DB_PASSWORD; do
    value="${!name:-}"
    [[ ${#value} -ge 16 && ${#value} -le 32 && "$value" =~ ^[A-Za-z0-9@#%_*?!+\-]+$ && "$value" =~ [A-Z] && "$value" =~ [a-z] && "$value" =~ [0-9] && "$value" =~ [@#%_*?!+\-] ]] || {
        echo "$name must be a dedicated 16-32 character local password using the documented character set." >&2; exit 2;
    }
done
sql() { gsql -X -d "$DB_NAME" -p "$DB_PORT" -v ON_ERROR_STOP=1 "$@"; }
ready=false
for ((attempt=1; attempt<=120; attempt++)); do
    if sql -tAc 'SELECT 1' 2>/dev/null | grep -qx 1; then ready=true; break; fi
    sleep 1
done
$ready || { echo 'gsql readiness timeout (120 attempts).' >&2; exit 1; }

# Serialize all invocations; the OS releases this lock even when a run fails.
exec 9> /var/lib/opengauss/data/.project-init.lock
flock -w 120 9 || { echo 'Could not acquire migration lock.' >&2; exit 1; }
identity_exists=$(sql -tAc "SELECT count(*) FROM pg_roles WHERE rolname='identity_app'")
trade_exists=$(sql -tAc "SELECT count(*) FROM pg_roles WHERE rolname='trade_app'")
{
    echo 'BEGIN;'
    if [ "$identity_exists" = 0 ]; then printf "CREATE USER identity_app WITH PASSWORD '%s' NOCREATEDB NOCREATEROLE;\n" "$IDENTITY_DB_PASSWORD"; fi
    if [ "$trade_exists" = 0 ]; then printf "CREATE USER trade_app WITH PASSWORD '%s' NOCREATEDB NOCREATEROLE;\n" "$TRADE_DB_PASSWORD"; fi
    cat <<'SQL'
REVOKE ALL ON DATABASE postgres FROM PUBLIC;
GRANT CONNECT ON DATABASE postgres TO identity_app, trade_app;
REVOKE ALL ON SCHEMA public FROM PUBLIC;
CREATE SCHEMA IF NOT EXISTS identity AUTHORIZATION identity_app;
CREATE SCHEMA IF NOT EXISTS trade AUTHORIZATION trade_app;
CREATE SCHEMA IF NOT EXISTS project_meta AUTHORIZATION omm;
REVOKE ALL ON SCHEMA identity FROM PUBLIC, trade_app;
REVOKE ALL ON SCHEMA trade FROM PUBLIC, identity_app;
REVOKE ALL ON SCHEMA project_meta FROM PUBLIC, identity_app, trade_app;
ALTER USER identity_app SET search_path TO identity;
ALTER USER trade_app SET search_path TO trade;
CREATE TABLE IF NOT EXISTS project_meta.schema_migrations (
    version VARCHAR(120) PRIMARY KEY,
    checksum CHAR(64) NOT NULL,
    applied_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP
);
COMMIT;
SQL
} | sql >/dev/null

mapfile -t migrations < <(find /project-db/migrations -maxdepth 1 -type f -name 'V[0-9]*__*.sql' | sort)
[ ${#migrations[@]} -gt 0 ] || { echo 'No migrations found.' >&2; exit 1; }
for file in "${migrations[@]}"; do
    version=$(basename "$file")
    [[ "$version" =~ ^V[0-9]{3}__[a-z0-9_]+\.sql$ ]] || { echo 'Unsafe migration filename.' >&2; exit 1; }
    checksum=$(sha256sum "$file" | cut -d ' ' -f 1)
    previous=$(sql -tAc "SELECT checksum FROM project_meta.schema_migrations WHERE version='$version'")
    if [ -n "$previous" ]; then
        [ "$previous" = "$checksum" ] || { echo "Migration checksum mismatch: $version" >&2; exit 1; }
        echo "SKIP $version (checksum verified)"
        continue
    fi
    # DDL, dictionary inserts and successful migration registration share one transaction.
    { echo 'BEGIN;'; cat "$file"; printf "\nRESET ROLE; INSERT INTO project_meta.schema_migrations(version,checksum) VALUES ('%s','%s');\nCOMMIT;\n" "$version" "$checksum"; } | sql >/dev/null
    echo "APPLIED $version"
done
sql -tAc "SELECT 'migrations=' || count(*) FROM project_meta.schema_migrations; SELECT 'catalog_versions=' || count(*) FROM trade.catalog_versions; SELECT 'skus=' || count(*) FROM trade.skus; SELECT 'fields=' || count(*) FROM trade.fields; SELECT 'options=' || count(*) FROM trade.options;"
echo 'Initialization complete.'
