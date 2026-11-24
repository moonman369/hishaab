#!/usr/bin/env bash
# Local smoke test of the running backend (dev profile). Synthetic messages only (HLD D-25).
#   usage (Git Bash, from anywhere): scripts/smoke-test.sh [base-url]   (default http://localhost:8080)
# Reads HISHAAB_LOGIN_USER / HISHAAB_LOGIN_PASSWORD from the repo-root .env (or the environment).
set -euo pipefail
cd "$(dirname "$0")/.."   # repo root
BASE="${1:-http://localhost:8080}"
if [ -f .env ]; then set -a; . ./.env; set +a; fi
USER_NAME="${HISHAAB_LOGIN_USER:-${HISHAAB_DEV_USER:?set HISHAAB_LOGIN_USER in .env}}"
PASSWORD="${HISHAAB_LOGIN_PASSWORD:-${HISHAAB_DEV_PASSWORD:?set HISHAAB_LOGIN_PASSWORD in .env}}"
AUTH=(-u "$USER_NAME:$PASSWORD")
json() { python -c "import json,sys; d=json.load(sys.stdin); print($1)"; }

step() { printf '\n== %s\n' "$*"; }

step "1. health"
curl -sf "$BASE/actuator/health"; echo

step "2. who am I (password login)"
curl -sf "${AUTH[@]}" "$BASE/api/v1/auth/me"; echo

step "3. register a phone -> device token (shown once)"
DEVICE_TOKEN=$(curl -sf "${AUTH[@]}" -H 'Content-Type: application/json' -d '{"name":"smoke-test phone"}' \
  "$BASE/api/v1/devices" | json "d['deviceToken']")
echo "token: ${DEVICE_TOKEN:0:8}..."

step "4. the phone uploads two SMS (id = sha256(sender \\n body \\n receivedAtMs))"
NOW_MS=$(( $(date +%s) * 1000 ))
TODAY=$(date +%d-%m-%Y)
TODAY_SBI=$(LC_ALL=C date +%d%b%y)
RAND=$((RANDOM % 9000 + 1000))
sms() { # sender body ms
  local id; id=$(printf '%s\n%s\n%s' "$1" "$2" "$3" | sha256sum | cut -d' ' -f1)
  python -c "import json,sys; print(json.dumps({'id':sys.argv[1],'sender':sys.argv[2],'body':sys.argv[3],'receivedAtMs':int(sys.argv[4])}))" "$id" "$1" "$2" "$3"
}
A=$(sms "AX-AXISBK-S" "INR 450.00 debited from A/c no. XX20${RAND} on SMOKE CAFE  ${TODAY} 10:15:00 IST. Avl bal: INR 9550.00. Not you? SMS BLOCKCARD XX8820 to +919000000000 - Axis Bank" "$NOW_MS")
B=$(sms "VM-SBIUPI-S" "Dear UPI user A/C X${RAND} debited by 120.0 on date ${TODAY_SBI} trf to Smoke Tea Stall Refno 6${RAND}12345678. If not u? call 1800000000. -SBI" "$((NOW_MS + 1000))")
curl -sf -H "Authorization: Bearer $DEVICE_TOKEN" -H 'Content-Type: application/json' \
  -d "{\"messages\":[$A,$B]}" "$BASE/api/v1/ingest/sms"; echo

step "5. processing runs right after the upload; give it a moment"
sleep 3

step "6. transactions (newest first)"
curl -sf "${AUTH[@]}" "$BASE/api/v1/transactions?limit=5" \
  | json "'\n'.join(f\"{i['txnTime']}  {i['direction']} {i['amountPaise']/100:>9.2f}  {i['kind']:<8} {(i['merchant'] or {}).get('name','-')}\" for i in d['items'])"

step "7. this month's summary"
curl -sf "${AUTH[@]}" "$BASE/api/v1/summary?groupBy=category" \
  | json "f\"spent {d['spentPaise']/100:.2f}, received {d['receivedPaise']/100:.2f}, invested {d['investedPaise']/100:.2f}, open review {d['openReviewCount']}, mode {d['sourceMode']}\""

step "8. review queue size, categories"
curl -sf "${AUTH[@]}" "$BASE/api/v1/review/count"; echo
curl -sf "${AUTH[@]}" "$BASE/api/v1/categories" | json "', '.join(c['name'] for c in d)"

step "done. Swagger UI: $BASE/swagger-ui/index.html (sign in with the same user/password)"
