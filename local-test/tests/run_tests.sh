#!/usr/bin/env bash
# End-to-end tests for the custom Debezium Postgres connector plugin.
# Expects the docker compose stack in local-test/ to be up (see `make up`).
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RESULTS="$ROOT/results"
COMPOSE=(docker compose -f "$ROOT/docker-compose.yml")
CONNECT_URL="http://localhost:8083"
CW_URL="http://localhost:4566"
CONNECTOR="localtest-postgres"
TOPIC="localtest.public.customers"
CLASS="com.preply.msk.debezium.postgres.connect.DebeziumPostgresMetricsConnector"
CW_WAIT_SECONDS="${CW_WAIT_SECONDS:-100}"   # plugin starts exporting 60s after start, then every 15s

PASSED=0
FAILED=0
mkdir -p "$RESULTS"
: > "$RESULTS/kafka-events.jsonl"

section() { printf '\n==== %s ====\n' "$*"; }
pass()    { PASSED=$((PASSED+1)); printf '[PASS] %s\n' "$*"; }
fail()    { FAILED=$((FAILED+1)); printf '[FAIL] %s\n' "$*"; }
check()   { # check "<description>" <command...>
  local desc="$1"; shift
  if "$@" >/dev/null 2>&1; then pass "$desc"; else fail "$desc"; fi
}
psql_db() { "${COMPOSE[@]}" exec -T postgres psql -U postgres -d testdb -v ON_ERROR_STOP=1 -At "$@"; }
db()      { printf '[DB]    %s\n' "$1"; psql_db -c "$1"; }

# Consume the whole topic and print one "key | value" line per record.
consume() {
  "${COMPOSE[@]}" exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
    --bootstrap-server localhost:9092 --topic "$TOPIC" --from-beginning \
    --timeout-ms 15000 --property print.key=true --property key.separator=' | ' 2>/dev/null
}

show_events() { # prints events as evidence, appends to jsonl
  local events="$1"
  while IFS= read -r line; do
    [ -z "$line" ] && continue
    printf '[KAFKA EVENT] topic=%s %s\n' "$TOPIC" "$line"
    printf '%s\n' "$line" >> "$RESULTS/kafka-events.jsonl"
  done <<< "$events"
}

wait_for() { # wait_for <seconds> <command...>
  local secs="$1"; shift
  local i=0
  while [ "$i" -lt "$secs" ]; do
    if "$@" >/dev/null 2>&1; then return 0; fi
    sleep 1; i=$((i+1))
  done
  return 1
}

connector_running() {
  local s; s="$(curl -sf "$CONNECT_URL/connectors/$CONNECTOR/status")" || return 1
  echo "$s" | grep -q '"connector":{"state":"RUNNING"' && echo "$s" | grep -q '"tasks":\[{"id":0,"state":"RUNNING"'
}

# ---------------------------------------------------------------------------
section "1. Environment: Postgres 18 with logical replication"
VERSION="$(psql_db -c 'SHOW server_version')"
echo "[DB]    server_version = $VERSION"
check "Postgres major version is 18" bash -c "[[ '$VERSION' == 18* ]]"
WAL="$(psql_db -c 'SHOW wal_level')"
echo "[DB]    wal_level = $WAL"
check "wal_level is logical" test "$WAL" = "logical"

# ---------------------------------------------------------------------------
section "2. Plugin is discovered by Kafka Connect"
PLUGINS="$(curl -sf "$CONNECT_URL/connector-plugins")"
echo "$PLUGINS" | tr ',' '\n' | grep -i 'class' | head -20
check "custom connector class $CLASS is listed" bash -c "echo '$PLUGINS' | grep -q '$CLASS'"

# ---------------------------------------------------------------------------
section "3. Seed a row BEFORE the connector starts (to produce a snapshot event)"
db "DELETE FROM public.customers"
db "INSERT INTO public.customers (name, email) VALUES ('snapshot-user', 'snapshot@example.com')"

# ---------------------------------------------------------------------------
section "4. Register connector and wait for RUNNING"
curl -s -X DELETE "$CONNECT_URL/connectors/$CONNECTOR" >/dev/null 2>&1 || true
HTTP="$(curl -s -o /tmp/connector-create.out -w '%{http_code}' -X POST -H 'Content-Type: application/json' \
  --data @"$ROOT/connector.json" "$CONNECT_URL/connectors")"
echo "POST /connectors -> HTTP $HTTP"
check "connector created (HTTP 201)" test "$HTTP" = "201"
if wait_for 90 connector_running; then pass "connector and task are RUNNING"; else fail "connector and task are RUNNING"; fi
curl -sf "$CONNECT_URL/connectors/$CONNECTOR/status" || true; echo

# ---------------------------------------------------------------------------
section "5. Custom plugin start() ran (log evidence)"
"${COMPOSE[@]}" logs --no-color connect > "$RESULTS/connect.log" 2>&1
grep -E 'Connect JMX Port|JMX Service URL|Started JMX Server' "$RESULTS/connect.log" | sed 's/^/[CONNECT LOG] /'
check "log: custom start() printed configuration" grep -q 'Connect JMX Port -' "$RESULTS/connect.log"
check "log: JMX server started successfully"      grep -q 'Started JMX Server Successfully' "$RESULTS/connect.log"

# ---------------------------------------------------------------------------
section "6. Snapshot event reaches Kafka"
sleep 5   # let the snapshot finish and flush
EVENTS="$(consume)"
show_events "$EVENTS"
check "snapshot record (op=r) for snapshot-user is in $TOPIC" bash -c "echo '$EVENTS' | grep 'snapshot-user' | grep -q '\"__op\":\"r\"'"

# ---------------------------------------------------------------------------
section "7. Live CDC: INSERT / UPDATE / DELETE in Postgres -> events in Kafka"
db "INSERT INTO public.customers (name, email) VALUES ('alice', 'alice@example.com')"
db "UPDATE public.customers SET email = 'alice+updated@example.com' WHERE name = 'alice'"
db "DELETE FROM public.customers WHERE name = 'alice'"
sleep 5
EVENTS="$(consume)"
echo "--- all records now in $TOPIC ---"
show_events "$EVENTS"
check "create event (op=c) for alice"  bash -c "echo '$EVENTS' | grep 'alice@example.com' | grep -q '\"__op\":\"c\"'"
check "update event (op=u) for alice"  bash -c "echo '$EVENTS' | grep 'alice+updated@example.com' | grep -q '\"__op\":\"u\"'"
check "delete event (op=d) for alice"  bash -c "echo '$EVENTS' | grep 'alice' | grep -q '\"__op\":\"d\"'"
# 1 snapshot + 1 insert + 1 update + 1 delete = 4 records with a value (plus a tombstone)
VALUE_COUNT="$(echo "$EVENTS" | grep -vc ' | null$' || true)"
echo "records with a value: $VALUE_COUNT (expected 4)"
check "exactly 4 change events (r, c, u, d)" test "$VALUE_COUNT" = "4"

# ---------------------------------------------------------------------------
section "8. Replication slot is active in Postgres"
SLOT="$(psql_db -c "SELECT slot_name || ' plugin=' || plugin || ' active=' || active FROM pg_replication_slots WHERE slot_name='debezium'")"
echo "[DB]    $SLOT"
check "replication slot 'debezium' (pgoutput) is active" bash -c "[[ '$SLOT' == *'plugin=pgoutput active=true'* ]]"

# ---------------------------------------------------------------------------
section "9. Plugin exports JMX metrics to CloudWatch (LocalStack)"
echo "Waiting up to ${CW_WAIT_SECONDS}s for the first export (60s initial delay + 15s period)..."
cw_has_metric() {
  curl -sf -X POST "$CW_URL/" -H 'Content-Type: application/x-www-form-urlencoded' \
    -H 'Authorization: AWS4-HMAC-SHA256 Credential=test/20260101/us-east-1/monitoring/aws4_request' \
    --data 'Action=ListMetrics&Version=2010-08-01&Namespace=MSK_Connect' | grep -q 'MilliSecondsBehindSource'
}
if wait_for "$CW_WAIT_SECONDS" cw_has_metric; then
  pass "CloudWatch namespace MSK_Connect has MilliSecondsBehindSource"
else
  fail "CloudWatch namespace MSK_Connect has MilliSecondsBehindSource"
fi
curl -s -X POST "$CW_URL/" -H 'Content-Type: application/x-www-form-urlencoded' \
  -H 'Authorization: AWS4-HMAC-SHA256 Credential=test/20260101/us-east-1/monitoring/aws4_request' \
  --data 'Action=ListMetrics&Version=2010-08-01&Namespace=MSK_Connect' | sed 's/^/[CLOUDWATCH] /' | head -40
"${COMPOSE[@]}" logs --no-color connect > "$RESULTS/connect.log" 2>&1
grep -E 'Object Instance' "$RESULTS/connect.log" | tail -3 | sed 's/^/[CONNECT LOG] /'

# ---------------------------------------------------------------------------
section "SUMMARY"
{
  echo "passed: $PASSED"
  echo "failed: $FAILED"
} | tee "$RESULTS/summary.txt"
echo "Evidence: $RESULTS/{test-run.log,connect.log,kafka-events.jsonl,summary.txt}"
[ "$FAILED" -eq 0 ]
