#!/usr/bin/env bash
# SPEC-090 acceptance, locally: AC-090-1 (HTTPS through Nginx) and AC-090-2 (backup, restore, same row counts).
# Own project, volumes and ports; removed at the end. Synthetic data only.
set -euo pipefail
export MSYS_NO_PATHCONV=1
cd "$(dirname "$0")/../.."
W=infra/test/.work
H=api.hishaab.moonman.in   # resolved to 127.0.0.1 below; the real host is never contacted
PORT=18443
rm -rf "$W" && mkdir -p "$W/tls"
MSYS_NO_PATHCONV=1 openssl req -x509 -newkey rsa:2048 -nodes -days 2 -subj "/CN=$H" -addext "subjectAltName=DNS:$H" \
  -keyout "$W/tls/privkey.pem" -out "$W/tls/fullchain.pem" 2>/dev/null
docker build -q -t hishaab-backup:e2e infra/backup >/dev/null
docker run --rm hishaab-backup:e2e age-keygen 2>/dev/null > "$W/key.txt"
PW=e2e-password-0123456789
cat > "$W/env" <<EOF
E2E_NGINX=${E2E_NGINX:-nginx:1.18-alpine}
HISHAAB_BACKEND_PORT=18081
HISHAAB_WEB_ORIGIN=https://hishaab.moonman.in
HISHAAB_IMAGE=hishaab-backend:e2e
HISHAAB_BACKUP_IMAGE=hishaab-backup:e2e
HISHAAB_DB_PASSWORD=e2e-db-password
HISHAAB_ALLOWED_EMAIL=owner@example.test
HISHAAB_JWT_KEY=e2e-only-key-0123456789-0123456789-0123
HISHAAB_LOGIN_USER=owner@example.test
HISHAAB_LOGIN_PASSWORD=$PW
BACKUP_AGE_RECIPIENT=$(grep -o 'age1[a-z0-9]*' "$W/key.txt" | head -1)
BACKUP_DEST=oci:backups/hishaab
BACKUP_S3_ENDPOINT=http://s3:9000
BACKUP_S3_ACCESS_KEY=testkey
BACKUP_S3_SECRET_KEY=testsecret
EOF
# What certbot --nginx --redirect does to the site file: TLS on 443, redirect on 80. 8081 -> the container's 8080.
{ sed -e 's/listen 80;/listen 443 ssl; ssl_certificate \/etc\/nginx\/tls\/fullchain.pem; ssl_certificate_key \/etc\/nginx\/tls\/privkey.pem;/' \
      -e '/listen \[::\]:80;/d' -e 's/127.0.0.1:8081/127.0.0.1:8080/' infra/nginx/$H.conf
  echo "server { listen 80; server_name $H; return 301 https://\$host\$request_uri; }"; } > "$W/site.conf"
dc() { docker compose -p hishaab-e2e --env-file "$W/env" -f infra/docker-compose.yml -f infra/test/docker-compose.e2e.yml "$@"; }
cleanup() { r=$?; set +e; [ $r = 0 ] || dc logs --tail 40 backend nginx backup 2>&1 | tail -80; dc down -v --remove-orphans >/dev/null 2>&1; rm -rf "$W"; exit $r; }
trap cleanup EXIT
ok() { echo "ok   $*"; }
fail() { echo "FAIL $*"; exit 1; }
C=(curl -s --max-time 20 --cacert "$W/tls/fullchain.pem" --ssl-no-revoke --resolve "$H:$PORT:127.0.0.1")
code() { "${C[@]}" -o /dev/null -w '%{http_code}' "$@" || true; }
U="https://$H:$PORT"

dc up -d --build --wait --wait-timeout 300
"${C[@]}" "$U/actuator/health" | grep -q '"UP"' && ok "AC-090-1 health is UP through Nginx over HTTPS" || fail health
[ "$(code "$U/api/v1/auth/me")" = 401 ] && ok "API needs a login" || fail "API open"
[ "$(code -u "owner@example.test:$PW" "$U/api/v1/auth/me")" = 200 ] && ok "password login works over HTTPS" || fail login
[ "$(code "$U/v3/api-docs")" = 404 ] && [ "$(dc exec -T backend bash -c 'exec 3<>/dev/tcp/127.0.0.1/8080; printf "GET /v3/api-docs HTTP/1.0\r\n\r\n" >&3; head -1 <&3' | grep -c ' 404')" = 1 ] && ok "API docs are off in prod (in the backend too)" || fail "API docs reachable"
[ "$(code "$U/actuator/env")" = 404 ] && ok "only health is exposed" || fail "actuator exposed"
curl -sI --max-time 10 -H "Host: $H" http://127.0.0.1:18080/x | grep -qi "^location: https://$H/x" && ok "HTTP redirects to HTTPS" || fail redirect
docker inspect -f '{{json .NetworkSettings.Ports}}' "$(dc ps -q backend)" | grep -q '0\.0\.0\.0\|"::"' && fail "backend reachable from outside" || ok "the backend port is only on 127.0.0.1"
curl -s --max-time 10 http://127.0.0.1:18081/actuator/health | grep -q '"UP"' && ok "Nginx's port answers on the host" || fail "port"
[ "$(code -X OPTIONS -H 'Origin: https://hishaab.moonman.in' -H 'Access-Control-Request-Method: PATCH' "$U/api/v1/settings")" = 200 ] && ok "the web app's origin may call the API" || fail cors
[ "$(code -X OPTIONS -H 'Origin: https://evil.example' -H 'Access-Control-Request-Method: PATCH' "$U/api/v1/settings")" = 403 ] && ok "other origins may not" || fail "cors open"
curl -s --max-time 10 -H 'X-Forwarded-Proto: https' -u "owner@example.test:$PW" -H "Host: $H" http://127.0.0.1:18080/api/v1/auth/me | grep -q PASSWORD && fail "spoofed https accepted" || ok "a spoofed X-Forwarded-Proto does not help"
[ -z "$(docker inspect -f '{{range $p, $b := .NetworkSettings.Ports}}{{range $b}}{{.HostPort}}{{end}}{{end}}' "$(dc ps -q postgres)")" ] && ok "R-090-2 Postgres has no host port" || fail "Postgres published"
[ "$(dc exec -T backend id -u)" = 10001 ] && ok "backend is not root" || fail root
dc logs backend | grep -q 'The following 1 profile is active: "prod"' && ok "R-090-3 prod profile" || fail profile

T=$("${C[@]}" -u "owner@example.test:$PW" -H 'Content-Type: application/json' -d '{"name":"e2e"}' "$U/api/v1/devices" | grep -o 'hdt_[A-Za-z0-9_-]*')
MS=$(( $(date +%s) * 1000 ))
B="Dear UPI user A/C X4321 debited by 120.0 on date $(LC_ALL=C date +%d%b%y) trf to E2E Stall Refno 600000000001. If not u? call 1800000000. -SBI"
ID=$(printf '%s\n%s\n%s' VM-SBIUPI-S "$B" "$MS" | sha256sum | cut -d' ' -f1)
[ "$(code -H "Authorization: Bearer $T" -H 'Content-Type: application/json' -d "{\"messages\":[{\"id\":\"$ID\",\"sender\":\"VM-SBIUPI-S\",\"body\":\"$B\",\"receivedAtMs\":$MS}]}" "$U/api/v1/ingest/sms")" = 200 ] || fail upload
for _ in $(seq 20); do [ "$(dc exec -T postgres psql -U hishaab -d hishaab -Atc 'SELECT count(*) FROM transaction')" = 1 ] && break; sleep 1; done
ok "an uploaded SMS became a transaction"

counts() { dc exec -T postgres psql -U hishaab -d "$1" -Atc "SELECT tablename, (xpath('/row/c/text()', query_to_xml('SELECT count(*) AS c FROM ' || quote_ident(tablename), false, true, '')))[1]::text FROM pg_tables WHERE schemaname='public' ORDER BY 1"; }
dc exec -T backup backup.sh
F=$(dc exec -T backup sh -c 'rclone lsf "$BACKUP_DEST"')
echo "$F" | grep -q '^hishaab-.*\.dump\.age' && ok "AC-090-2 backup is in object storage" || fail "no backup"
dc exec -T backup sh -c 'rclone cat "$BACKUP_DEST/$(rclone lsf "$BACKUP_DEST")" | head -c 21' | grep -q age-encryption.org && ok "the stored file is encrypted" || fail plain
R=$(dc run --rm -T --no-deps -v "$(pwd -W 2>/dev/null || pwd)/$W/key.txt:/run/key:ro" --user root backup restore.sh latest /run/key 2>&1) && fail "restore overwrote a live database"
echo "$R" | grep -q refusing && ok "restore refuses a database that has tables" || fail "unexpected: $R"
dc exec -T postgres createdb -U hishaab restore_test
dc run --rm -T --no-deps --user root -e PGDATABASE=restore_test -v "$(pwd -W 2>/dev/null || pwd)/$W/key.txt:/run/key:ro" backup restore.sh latest /run/key
diff <(counts hishaab) <(counts restore_test) && ok "AC-090-2 restored row counts are identical" || fail "row counts differ"
dc exec -T backup sh -c 'BACKUP_AGE_RECIPIENT=bad backup.sh' >/dev/null 2>&1 && fail "a broken backup reported success" || ok "a failing backup fails loudly"
echo "ALL PASSED"
