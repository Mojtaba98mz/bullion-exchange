#!/usr/bin/env bash
# Buys 1 g of gold through the running stack and checks the whole path:
# deposit → quote → order → ledger reservation → hedge → booking → balances → one trace across services.
# Needs curl and jq. Exits non-zero on the first thing that is wrong.
set -euo pipefail

PRICE=${PRICE_URL:-http://localhost:8081}
LEDGER=${LEDGER_URL:-http://localhost:8082}
TRADING=${TRADING_URL:-http://localhost:8083}
GRAFANA=${GRAFANA_URL:-http://localhost:3000}
TEMPO_UID=${TEMPO_DATASOURCE_UID:-tempo}
HEALTH_TIMEOUT=${HEALTH_TIMEOUT:-120}

fail() { echo "smoke test FAILED: $*" >&2; exit 1; }
step() { echo "--> $*"; }

wait_healthy() {
  local name=$1 url=$2
  for _ in $(seq 1 "$HEALTH_TIMEOUT"); do
    if [ "$(curl -fsS "$url/actuator/health" 2>/dev/null | jq -r .status 2>/dev/null)" = "UP" ]; then
      return 0
    fi
    sleep 1
  done
  fail "$name is not healthy at $url after ${HEALTH_TIMEOUT}s"
}

step "waiting for services"
wait_healthy price-service "$PRICE"
wait_healthy ledger-service "$LEDGER"
wait_healthy trading-service "$TRADING"

CUSTOMER="smoke-$(date +%s)-$RANDOM"
step "depositing EUR 1000.00 for $CUSTOMER"
curl -fsS -X POST "$LEDGER/api/v1/customers/$CUSTOMER/deposits" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $CUSTOMER-deposit" \
  -d '{"amountEur": 1000.00}' > /dev/null || fail "deposit refused"

step "getting a quote for 1 g XAU (prices may take a few seconds to arrive)"
QUOTE=""
for _ in $(seq 1 60); do
  RESPONSE=$(curl -sS -w '\n%{http_code}' -X POST "$TRADING/api/v1/customers/$CUSTOMER/quotes" \
    -H 'Content-Type: application/json' -d '{"metal": "XAU", "side": "BUY", "grams": 1}')
  if [ "$(tail -n1 <<< "$RESPONSE")" = "201" ]; then
    QUOTE=$(sed '$d' <<< "$RESPONSE")
    break
  fi
  sleep 1
done
[ -n "$QUOTE" ] || fail "no quote after 60s (last response: $RESPONSE)"
QUOTE_ID=$(jq -r .quoteId <<< "$QUOTE")
TOTAL=$(jq -r .total <<< "$QUOTE")
echo "    quote $QUOTE_ID: EUR $TOTAL"

step "placing the order"
HEADERS=$(mktemp)
ORDER=$(curl -sS -D "$HEADERS" -X POST "$TRADING/api/v1/customers/$CUSTOMER/orders" \
  -H 'Content-Type: application/json' -H "Idempotency-Key: $CUSTOMER-order" \
  -d "{\"quoteId\": \"$QUOTE_ID\"}")
ORDER_ID=$(jq -r .orderId <<< "$ORDER")
TRACE_ID=$(grep -i '^x-trace-id:' "$HEADERS" | cut -d' ' -f2 | tr -d '\r\n')
rm -f "$HEADERS"
[ "$ORDER_ID" != "null" ] || fail "order refused: $ORDER"
[ -n "$TRACE_ID" ] || fail "order response has no X-Trace-Id header"
echo "    order $ORDER_ID, trace $TRACE_ID"

step "waiting for the order to fill"
STATUS=""
for _ in $(seq 1 60); do
  STATUS=$(curl -fsS "$TRADING/api/v1/customers/$CUSTOMER/orders/$ORDER_ID" | jq -r .status)
  case "$STATUS" in
    FILLED) break ;;
    REJECTED) fail "order $ORDER_ID was rejected" ;;
  esac
  sleep 1
done
[ "$STATUS" = "FILLED" ] || fail "order $ORDER_ID is $STATUS after 60s, expected FILLED"

step "checking balances"
BALANCES=$(curl -fsS "$LEDGER/api/v1/customers/$CUSTOMER/balances")
XAU=$(jq -r '.[] | select(.asset == "XAU") | .balance' <<< "$BALANCES")
EUR=$(jq -r '.[] | select(.asset == "EUR") | .balance' <<< "$BALANCES")
EXPECTED_EUR=$(awk -v t="$TOTAL" 'BEGIN { printf "%.2f", 1000 - t }')
[ "$(awk -v x="$XAU" 'BEGIN { printf "%.4f", x }')" = "1.0000" ] || fail "XAU balance is $XAU, expected 1.0000"
[ "$(awk -v e="$EUR" 'BEGIN { printf "%.2f", e }')" = "$EXPECTED_EUR" ] || fail "EUR balance is $EUR, expected $EXPECTED_EUR"

step "finding the trace in Grafana (Tempo)"
SERVICES=""
for _ in $(seq 1 30); do
  SERVICES=$(curl -fsS "$GRAFANA/api/datasources/proxy/uid/$TEMPO_UID/api/traces/$TRACE_ID" 2>/dev/null \
    | jq -r '[.. | objects | select(.key? == "service.name") | .value.stringValue] | unique | join(",")' \
    2>/dev/null || true)
  if [[ "$SERVICES" == *trading-service* && "$SERVICES" == *ledger-service* ]]; then
    break
  fi
  sleep 2
done
[[ "$SERVICES" == *trading-service* && "$SERVICES" == *ledger-service* ]] \
  || fail "trace $TRACE_ID should span trading-service and ledger-service, found: '${SERVICES}'"

echo "smoke test passed: order $ORDER_ID FILLED, trace $TRACE_ID spans trading-service and ledger-service"
