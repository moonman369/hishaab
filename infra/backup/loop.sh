#!/usr/bin/env bash
# Nightly at BACKUP_HOUR_UTC (20:00 UTC = 01:30 IST). A failed night is retried every 15 minutes.
set -u
touch /tmp/last-success   # the 26-hour clock of the health check starts now
trap 'exit 0' TERM INT
while true; do
  now=$(date -u +%s)
  next=$(( now - now % 86400 + ${BACKUP_HOUR_UTC:-20} * 3600 ))
  [ "$next" -gt "$now" ] || next=$(( next + 86400 ))
  echo "event=backup_scheduled at=$(date -u -d "@$next" +%FT%TZ)"
  sleep $(( next - now )) & wait $!
  until backup.sh; do
    echo "event=backup_failed retry_in=15m" >&2
    sleep 900 & wait $!
  done
done
