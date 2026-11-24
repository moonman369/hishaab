#!/usr/bin/env bash
# deploy.sh <image>: on the VM. Backup, start the new image, wait until healthy, else start the previous one again.
set -euo pipefail
image="${1:?image}"
cd /opt/hishaab/app
dc() { docker compose --env-file /opt/hishaab/hishaab.env -f infra/docker-compose.yml "$@"; }
previous=$(docker inspect -f '{{.Config.Image}}' "$(dc ps -q backend)" 2>/dev/null || true)
docker pull -q "$image"
dc build -q backup
if [ -n "$previous" ]; then
  dc up -d --no-deps --wait --wait-timeout 60 postgres
  dc run --rm -T backup backup.sh          # no backup, no deploy
fi
if HISHAAB_IMAGE="$image" dc up -d --no-build --wait --wait-timeout 240; then
  sed -i '/^HISHAAB_IMAGE=/d' /opt/hishaab/hishaab.env
  echo "HISHAAB_IMAGE=$image" >> /opt/hishaab/hishaab.env
  dc exec -T nginx nginx -s reload         # picks up config changes
  echo "event=deployed image=$image"
else
  echo "event=deploy_failed image=$image" >&2
  [ -z "$previous" ] || HISHAAB_IMAGE="$previous" dc up -d --no-build --wait --wait-timeout 240
  exit 1
fi
