#!/usr/bin/env bash
# restore.sh <backup-name | latest> <age-identity-file>
# Restores into the EMPTY database named by PGHOST/PGDATABASE. Refuses to touch one that has tables.
set -euo pipefail
which="${1:?backup name or 'latest'}"
identity="${2:?age identity (private key) file}"
if [ "$which" = latest ]; then
  which=$(rclone lsf --include 'hishaab-*.dump.age' "$BACKUP_DEST" | sort | tail -1)
  [ -n "$which" ] || { echo "no backups in $BACKUP_DEST" >&2; exit 1; }
fi
tables=$(psql -XAtc "SELECT count(*) FROM pg_tables WHERE schemaname = 'public'")
[ "$tables" = 0 ] || { echo "refusing: database $PGDATABASE on $PGHOST already has $tables tables" >&2; exit 1; }
echo "restoring $which into $PGDATABASE on $PGHOST"
rclone cat "$BACKUP_DEST/$which" | age -d -i "$identity" | pg_restore --no-owner --no-privileges --exit-on-error --single-transaction -d "$PGDATABASE"
echo "event=restore_done name=$which"
