#!/usr/bin/env bash
# Asks a running server what matters: does it answer, does it let a visitor in, does it read a receipt?
#
#   bash scripts/smoke.sh http://localhost:4017
#   bash scripts/smoke.sh https://masroof-api.onrender.com
#
# The demo has to be switched on there. It needs curl and openssl and leaves one visitor behind, who goes away after two days.
set -euo pipefail
server="${1:?Which server? For example http://localhost:4017}/api"

uuid() { openssl rand -hex 16 | sed -E 's/(.{8})(.{4}).(.{3}).(.{3})(.{12})/\1-\2-4\3-8\4-\5/'; }
value() { sed -nE "s/.*\"$1\":\"([^\"]*)\".*/\1/p" <<< "$2"; }
give_up() { echo "$1" >&2; exit 1; }

echo "Waiting for $server"
for ((i = 0; ; i++)); do
  health="$(curl -sS -m 70 "$server/health" 2> /dev/null || true)"
  [ "$(value status "$health")" = ok ] && break
  [ "$i" -lt 200 ] || give_up "It is not ready: ${health:-no answer}"
  sleep 3
done
echo "$health"

session="$(curl -fsS -m 60 -X POST "$server/auth/demo" -H "content-type: application/json" -d '{"role":"employee","client":"native"}')"
token="$(value accessToken "$session")"
[ -n "$token" ] || give_up "No visitor gets in"
echo "A visitor is in"

receipt="$(uuid)"
curl -fsS -m 60 -X POST "$server/receipts/sample" -H "authorization: Bearer $token" -H "idempotency-key: $(uuid)" \
  -H "content-type: application/json" -d "{\"id\":\"$receipt\",\"sample\":\"client-lunch\"}" -o /dev/null
for ((i = 0; ; i++)); do
  answer="$(curl -fsS -m 60 "$server/receipts/$receipt" -H "authorization: Bearer $token")"
  case "$(value state "$answer")" in
    done) break ;;
    failed) give_up "The receipt could not be read: $answer" ;;
  esac
  [ "$i" -lt 120 ] || give_up "Nobody reads the receipt: $answer"
  sleep 1
done
echo "$answer"
grep -q '"outcome":"complete"' <<< "$answer" || give_up "Read, but not everything: merchant, day and total should be sure"
echo "The receipt is read. Everything works."
