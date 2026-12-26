#!/usr/bin/env bash
set -euo pipefail

base="${SERVER_BASE:-http://127.0.0.1:8080}"
if [[ ! $base =~ ^http://127[.]0[.]0[.]1(:([1-9][0-9]{0,4}))?$ ]] || (( ${BASH_REMATCH[2]:-80} > 65535 )); then
  echo 'SERVER_BASE must be http://127.0.0.1 with an optional numeric port' >&2
  exit 2
fi
: "${DEMO_ANA_PASSWORD:?Set DEMO_ANA_PASSWORD in the demo server environment}"
: "${DEMO_BETO_PASSWORD:?Set DEMO_BETO_PASSWORD in the demo server environment}"
run_id="$(date +%s)-$$"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

demo_request() {
  command curl -q --noproxy '*' --proto '=http' --max-time 15 "$@"
}

csrf() {
  local user="$1" password="$2" jar="$3"
  demo_request -fsS -u "$user:$password" -c "$jar" -b "$jar" "$base/api/v1/csrf" | jq -er .token
}
post() {
  local user="$1" password="$2" jar="$3" token="$4" key="$5" path="$6" body="$7"
  demo_request -fsS -u "$user:$password" -b "$jar" -c "$jar" -H 'Content-Type: application/json' \
    -H "X-CSRF-TOKEN: $token" -H "Idempotency-Key: $run_id-$key" -d "$body" "$base$path"
}
get() { demo_request -fsS -u "$1:$2" "$base$3"; }

ana_jar="$tmp/ana.cookies"; beto_jar="$tmp/beto.cookies"
ana_token="$(csrf ana "$DEMO_ANA_PASSWORD" "$ana_jar")"
beto_token="$(csrf beto "$DEMO_BETO_PASSWORD" "$beto_jar")"
ana="$(post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" account-ana /api/v1/accounts '{"name":"Principal Ana","type":"ACCOUNT"}')"
beto="$(post beto "$DEMO_BETO_PASSWORD" "$beto_jar" "$beto_token" account-beto /api/v1/accounts '{"name":"Principal Beto","type":"ACCOUNT"}')"
ana_id="$(jq -er .id <<<"$ana")"; beto_id="$(jq -er .id <<<"$beto")"
ana_replay="$(post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" account-ana /api/v1/accounts '{"name":"Principal Ana","type":"ACCOUNT"}')"
test "$(jq -er .id <<<"$ana_replay")" = "$ana_id"
conflict_status="$(demo_request -sS -o "$tmp/idempotency-conflict.json" -w '%{http_code}' -u "ana:$DEMO_ANA_PASSWORD" -b "$ana_jar" -c "$ana_jar" \
  -H 'Content-Type: application/json' -H "X-CSRF-TOKEN: $ana_token" -H "Idempotency-Key: $run_id-account-ana" \
  -d '{"name":"Different account","type":"ACCOUNT"}' "$base/api/v1/accounts")"
test "$conflict_status" = 409
cp "$ana_jar" "$tmp/ana-a.cookies"; cp "$ana_jar" "$tmp/ana-b.cookies"
post ana "$DEMO_ANA_PASSWORD" "$tmp/ana-a.cookies" "$ana_token" concurrent-account /api/v1/accounts '{"name":"Concurrent","type":"ACCOUNT"}' >"$tmp/concurrent-a.json" & request_a=$!
post ana "$DEMO_ANA_PASSWORD" "$tmp/ana-b.cookies" "$ana_token" concurrent-account /api/v1/accounts '{"name":"Concurrent","type":"ACCOUNT"}' >"$tmp/concurrent-b.json" & request_b=$!
wait "$request_a"; wait "$request_b"
test "$(jq -er .id "$tmp/concurrent-a.json")" = "$(jq -er .id "$tmp/concurrent-b.json")"
deposit="$(post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" deposit /api/v1/demo/deposits "{\"destination\":\"$ana_id\",\"amount\":100.00}")"
deposit_limit_status="$(demo_request -sS -o "$tmp/deposit-limit.json" -w '%{http_code}' -u "ana:$DEMO_ANA_PASSWORD" -b "$ana_jar" -c "$ana_jar" \
  -H 'Content-Type: application/json' -H "X-CSRF-TOKEN: $ana_token" -H "Idempotency-Key: $run_id-deposit-second" \
  -d "{\"destination\":\"$ana_id\",\"amount\":1.00}" "$base/api/v1/demo/deposits")"
test "$deposit_limit_status" = 409
pocket="$(post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" pocket /api/v1/accounts "{\"name\":\"Viagem\",\"type\":\"POCKET\",\"parentId\":\"$ana_id\",\"goal\":200.00}")"
pocket_id="$(jq -er .id <<<"$pocket")"
post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" reserve /api/v1/transfers "{\"source\":\"$ana_id\",\"destination\":\"$pocket_id\",\"amount\":25.00}" >/dev/null
redeem_body="$(jq -nc --arg source "$pocket_id" --arg destination "$ana_id" '{source:$source,destination:$destination,amount:10.00,serializable:true}')"
post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" redeem /api/v1/transfers "$redeem_body" >/dev/null
post ana "$DEMO_ANA_PASSWORD" "$ana_jar" "$ana_token" transfer /api/v1/transfers "{\"source\":\"$ana_id\",\"destination\":\"$beto_id\",\"amount\":30.00}" >/dev/null

printf 'Ana account: '; get ana "$DEMO_ANA_PASSWORD" "/api/v1/accounts/$ana_id" | jq '{balance,free,reserved,total}'
printf 'Ana pocket: '; get ana "$DEMO_ANA_PASSWORD" "/api/v1/accounts/$pocket_id" | jq '{balance,goal,parent_id}'
printf 'Beto account: '; get beto "$DEMO_BETO_PASSWORD" "/api/v1/accounts/$beto_id" | jq '{balance,total}'
history="$(demo_request -fsS -D "$tmp/history.headers" -u "ana:$DEMO_ANA_PASSWORD" "$base/api/v1/accounts/$ana_id/transactions?limit=2")"
echo "$history" | jq -e 'length == 2' >/dev/null
cursor="$(awk 'tolower($1)=="x-next-cursor:" {print $2}' "$tmp/history.headers" | tr -d '\r')"
test "$cursor" != ""
get ana "$DEMO_ANA_PASSWORD" "/api/v1/accounts/$ana_id/transactions?limit=2&cursor=$cursor" | jq -e 'length >= 1' >/dev/null
echo 'Ana statement pages: 2 (cursor verified)'
status="$(demo_request -sS -o "$tmp/cross-user.json" -w '%{http_code}' -u "beto:$DEMO_BETO_PASSWORD" "$base/api/v1/accounts/$ana_id")"
test "$status" = 404
echo 'Cross-user account read: 404 (as expected)'
cross_debit="$(demo_request -sS -o "$tmp/cross-debit.json" -w '%{http_code}' -u "beto:$DEMO_BETO_PASSWORD" -b "$beto_jar" -c "$beto_jar" \
  -H 'Content-Type: application/json' -H "X-CSRF-TOKEN: $beto_token" -H "Idempotency-Key: $run_id-cross-debit" \
  -d "{\"source\":\"$ana_id\",\"destination\":\"$beto_id\",\"amount\":1.00}" "$base/api/v1/transfers")"
test "$cross_debit" = 404
echo 'Cross-user debit: 404 (as expected)'
unauthenticated="$(demo_request -sS -o "$tmp/unauthenticated.json" -w '%{http_code}' "$base/api/v1/accounts/$ana_id")"
test "$unauthenticated" = 401
echo 'Unauthenticated account read: 401 (as expected)'
csrf_denied="$(demo_request -sS -o "$tmp/csrf-denied.json" -w '%{http_code}' -u "ana:$DEMO_ANA_PASSWORD" -b "$ana_jar" -c "$ana_jar" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $run_id-csrf-denied" \
  -d '{"name":"Blocked","type":"ACCOUNT"}' "$base/api/v1/accounts")"
test "$csrf_denied" = 403
echo 'Write without CSRF token: 403 (as expected)'
