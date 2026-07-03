#!/usr/bin/env bash
# Manual/CI smoke test: exercises the full Gateway -> Account Service flow against the
# real services (as started by `docker-compose up`), not a stand-in. Run after
# `docker-compose up -d --wait` (or once both /health endpoints report UP).
#
# Usage: ./smoke-test.sh

set -euo pipefail

GATEWAY="http://localhost:8080"
ACCOUNT_ID="acct-smoke-$(date +%s)"

echo "== Health checks =="
curl -sf "$GATEWAY/health" | grep -q '"status":"UP"' && echo "Gateway healthy"
curl -sf "http://localhost:8081/health" | grep -q '"status":"UP"' && echo "Account Service healthy"

echo "== Submitting out-of-order events for $ACCOUNT_ID =="
curl -sf -X POST "$GATEWAY/events" -H "Content-Type: application/json" -d '{
  "eventId": "smoke-evt-2",
  "accountId": "'"$ACCOUNT_ID"'",
  "type": "DEBIT",
  "amount": 25.00,
  "currency": "USD",
  "eventTimestamp": "2026-01-02T00:00:00Z"
}' > /dev/null
echo "Submitted later event first"

curl -sf -X POST "$GATEWAY/events" -H "Content-Type: application/json" -d '{
  "eventId": "smoke-evt-1",
  "accountId": "'"$ACCOUNT_ID"'",
  "type": "CREDIT",
  "amount": 100.00,
  "currency": "USD",
  "eventTimestamp": "2026-01-01T00:00:00Z"
}' > /dev/null
echo "Submitted earlier event second"

echo "== Re-submitting smoke-evt-1 (idempotency check) =="
DUP_STATUS=$(curl -s -o /dev/null -w "%{http_code}" -X POST "$GATEWAY/events" -H "Content-Type: application/json" -d '{
  "eventId": "smoke-evt-1",
  "accountId": "'"$ACCOUNT_ID"'",
  "type": "CREDIT",
  "amount": 100.00,
  "currency": "USD",
  "eventTimestamp": "2026-01-01T00:00:00Z"
}')
echo "Duplicate submission returned HTTP $DUP_STATUS (expect 200)"

echo "== Listing events (should be chronological: smoke-evt-1 then smoke-evt-2) =="
curl -sf "$GATEWAY/events?account=$ACCOUNT_ID"
echo

echo "== Checking balance (expect 75.00) =="
curl -sf "$GATEWAY/accounts/$ACCOUNT_ID/balance"
echo

echo "Smoke test complete."
