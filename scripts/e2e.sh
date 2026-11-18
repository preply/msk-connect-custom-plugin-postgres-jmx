#!/usr/bin/env bash
# End-to-end check: Postgres change -> custom Debezium connector -> Kafka topic.
# Registers the connector, writes rows, consumes the topic and asserts the events arrive.
set -euo pipefail

CONNECT_URL="${CONNECT_URL:-http://localhost:8083}"
CONNECTOR_NAME="postgres-metrics-local"
TOPIC="local.public.customers"
EXPECTED_EVENTS=3
DC="docker compose"

log() { printf '[e2e] %s\n' "$*"; }

log "waiting for Kafka Connect at ${CONNECT_URL}"
for _ in $(seq 1 90); do
  curl -fs "${CONNECT_URL}/connector-plugins" >/dev/null 2>&1 && break
  sleep 2
done
curl -fs "${CONNECT_URL}/connector-plugins" | grep -q 'DebeziumPostgresMetricsConnector' \
  || { log "custom connector plugin not loaded by Connect"; exit 1; }
log "custom connector plugin is loaded"

# Idempotent: replace any previous registration.
curl -fs -X DELETE "${CONNECT_URL}/connectors/${CONNECTOR_NAME}" >/dev/null 2>&1 || true
curl -fs -X POST -H 'Content-Type: application/json' \
  --data @connect/connector.json "${CONNECT_URL}/connectors" >/dev/null
log "connector ${CONNECTOR_NAME} registered"

log "waiting for connector and task to be RUNNING"
state=""
for _ in $(seq 1 60); do
  status=$(curl -fs "${CONNECT_URL}/connectors/${CONNECTOR_NAME}/status" || true)
  if echo "$status" | grep -q '"state":"RUNNING"' && echo "$status" | grep -q '"tasks":\[{[^]]*"state":"RUNNING"'; then
    state=RUNNING; break
  fi
  if echo "$status" | grep -q '"state":"FAILED"'; then
    log "connector FAILED: $status"; exit 1
  fi
  sleep 2
done
[ "$state" = RUNNING ] || { log "connector did not reach RUNNING: ${status:-no status}"; exit 1; }
log "connector RUNNING"

# Give the initial snapshot a moment to finish before generating streaming changes.
sleep 5

# Record the current end offset so the consumer only sees events produced by this run.
start_offset=$($DC exec -T kafka /opt/kafka/bin/kafka-get-offsets.sh \
  --bootstrap-server kafka:9092 --topic "${TOPIC}" 2>/dev/null | awk -F: '/^local/ {print $3}' | tail -1 || true)
start_offset=${start_offset:-0}
log "topic ${TOPIC} partition 0 starts at offset ${start_offset}"

log "writing ${EXPECTED_EVENTS} rows to public.customers"
$DC exec -T postgres psql -U postgres -d connector_test -q -c \
  "INSERT INTO public.customers (name, email) VALUES
     ('Ada', 'ada@example.com'),
     ('Grace', 'grace@example.com'),
     ('Linus', 'linus@example.com');"

log "consuming topic ${TOPIC} (expecting at least ${EXPECTED_EVENTS} events)"
out=$(mktemp)
$DC exec -T kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server kafka:9092 --topic "${TOPIC}" --partition 0 --offset "${start_offset}" \
  --max-messages "${EXPECTED_EVENTS}" --timeout-ms 90000 > "$out" 2>/dev/null || true

count=$(grep -c '"op"' "$out" || true)
cat "$out"
rm -f "$out"

if [ "${count}" -lt "${EXPECTED_EVENTS}" ]; then
  log "FAIL: received ${count} events, expected at least ${EXPECTED_EVENTS}"
  exit 1
fi
log "PASS: received ${count} Debezium change events from ${TOPIC}"
