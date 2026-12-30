#!/usr/bin/env bash
set -euo pipefail

# Restore a verified Villagov .dump archive into the running PostgreSQL container
# Usage: ./ops/restore-postgres.sh backups/villagov_20261230_033000.dump

if [ $# -lt 1 ]; then
  echo "Usage: $0 <path-to-dump-file>" >&2
  exit 1
fi

DUMP_FILE="$1"
if [ ! -f "$DUMP_FILE" ]; then
  echo "ERROR: Dump file not found: $DUMP_FILE" >&2
  exit 1
fi

CONTAINER_NAME="${CONTAINER_NAME:-villagov-postgres-prod}"
DB_NAME="${POSTGRES_DB:-villagov}"
DB_USER="${POSTGRES_USER:-villagov}"
BASENAME="$(basename "$DUMP_FILE")"

docker cp "$DUMP_FILE" "${CONTAINER_NAME}:/tmp/${BASENAME}"
docker exec "$CONTAINER_NAME" pg_restore \
  -U "$DB_USER" \
  -d "$DB_NAME" \
  --clean \
  --if-exists \
  --no-owner \
  --no-privileges \
  --single-transaction \
  "/tmp/${BASENAME}"
docker exec "$CONTAINER_NAME" rm -f "/tmp/${BASENAME}"

echo "[villagov-restore] Restore completed cleanly from ${DUMP_FILE}."
