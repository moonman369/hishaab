#!/usr/bin/env bash
# One backup: pg_dump -> age (public key) -> object storage. Nothing unencrypted is ever written to disk.
set -euo pipefail
umask 077
name="hishaab-$(date -u +%Y%m%dT%H%M%SZ).dump.age"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

pg_dump -Fc --no-owner --no-privileges | age -r "$BACKUP_AGE_RECIPIENT" -o "$tmp/$name"
rclone copyto "$tmp/$name" "$BACKUP_DEST/$name"

# The upload must really be there, whole, before anything old is removed.
local_size=$(stat -c %s "$tmp/$name")
remote_size=$(rclone lsf --format s "$BACKUP_DEST/$name")
[ "$local_size" = "$remote_size" ] || { echo "event=backup_failed reason=size_mismatch" >&2; exit 1; }

touch /tmp/last-success
rclone delete --min-age "${BACKUP_KEEP_DAYS:-30}d" --include 'hishaab-*.dump.age' "$BACKUP_DEST"
echo "event=backup_done name=$name bytes=$remote_size"
