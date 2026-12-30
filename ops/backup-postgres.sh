#!/usr/bin/env bash
set -euo pipefail

# Automated PostgreSQL atomic backup + integrity verification + retention pruning
# Usage (cron daily at 03:30): 30 3 * * * /path/to/villagov/ops/backup-postgres.sh

CONTAINER_NAME="${CONTAINER_NAME:-villagov-postgres-prod}"
DB_NAME="${POSTGRES_DB:-villagov}"
DB_USER="${POSTGRES_USER:-villagov}"
BACKUP_DIR="${BACKUP_DIR:-$(cd "$(dirname "$0")/.." && pwd)/backups}"
RETENTION_DAYS="${RETENTION_DAYS:-14}"

mkdir -p "$BACKUP_DIR"
STAMP="$(date -u +%Y%m%d_%H%M%S)"
FILENAME="villagov_${STAMP}.dump"
CONTAINER_PATH="/backups/${FILENAME}"
HOST_PATH="${BACKUP_DIR}/${FILENAME}"

echo "[villagov-backup] Creating compressed snapshot ${FILENAME}..."
docker exec "$CONTAINER_NAME" pg_dump \
  -U "$DB_USER" \
  -d "$DB_NAME" \
  -Fc \
  --no-owner \
  --no-privileges \
  -f "$CONTAINER_PATH"

echo "[villagov-backup] Verifying archive TOC with pg_restore --list..."
TABLE_COUNT="$(docker exec "$CONTAINER_NAME" pg_restore --list "$CONTAINER_PATH" | grep -c 'TABLE DATA' || true)"
if [ "$TABLE_COUNT" -lt 5 ]; then
  echo "[villagov-backup] ERROR: Backup verification failed (expected >= 5 TABLE DATA entries, got ${TABLE_COUNT})." >&2
  exit 1
fi

find "$BACKUP_DIR" -maxdepth 1 -name 'villagov_*.dump' -type f -mtime +"$RETENTION_DAYS" -delete
echo "[villagov-backup] OK: ${HOST_PATH} verified (${TABLE_COUNT} tables) and backups >${RETENTION_DAYS}d pruned."
