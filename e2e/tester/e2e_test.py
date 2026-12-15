"""End-to-end test for the Debezium Postgres connector with CloudWatch metrics.

Phases:
  1. wait for the plugin to be loaded by Kafka Connect, and store the database
     credentials in Secrets Manager (MiniStack)
  2. create the connector, with ${secretsmanager:...} references for the credentials
  3. wait for connector + task RUNNING
  4. insert rows into Postgres
  5. assert the change events reach Kafka
  6. assert JMX metrics reach CloudWatch (MiniStack), honoring the exclude filter
  7. restart the connector and assert streaming still works
"""

import datetime
import json
import os
import sys
import time
import uuid

import boto3
import botocore.exceptions
import psycopg
import requests
from confluent_kafka import Consumer

CONNECT_URL = os.environ["CONNECT_URL"].rstrip("/")
KAFKA_BOOTSTRAP = os.environ["KAFKA_BOOTSTRAP"]
PG_DSN = os.environ["PG_DSN"]
CONNECTOR_CLASS = os.environ["CONNECTOR_CLASS"]
AWS_ENDPOINT_URL = os.environ["AWS_ENDPOINT_URL"]
AWS_REGION = os.environ.get("AWS_REGION", "us-east-1")

CONNECTOR_NAME = "e2e-postgres"
# The connector reads its database credentials from this secret through the Secrets Manager config
# provider in the plugin ZIP. An unresolved reference would reach Postgres as the literal password.
DB_SECRET_NAME = "e2e/postgres"
DB_CREDENTIALS = {"username": "postgres", "password": "postgres"}
TOPIC_PREFIX = "e2e"
TOPIC = f"{TOPIC_PREFIX}.public.customers"
CW_NAMESPACE = "E2E_MSK_Connect"
CW_DIMENSIONS = [
    {"Name": "DBServerName", "Value": TOPIC_PREFIX},
    {"Name": "Type", "Value": "Streaming"},
]

CONNECTOR_CONFIG = {
    "connector.class": CONNECTOR_CLASS,
    "tasks.max": "1",
    "database.hostname": "postgres",
    "database.port": "5432",
    "database.user": f"${{secretsmanager:{DB_SECRET_NAME}:username}}",
    "database.password": f"${{secretsmanager:{DB_SECRET_NAME}:password}}",
    "database.dbname": "inventory",
    "topic.prefix": TOPIC_PREFIX,
    "plugin.name": "pgoutput",
    "slot.name": "e2e_slot",
    "publication.autocreate.mode": "filtered",
    "table.include.list": "public.customers",
    "snapshot.mode": "no_data",
    "connect.jmx.port": "1098",
    "cloudwatch.region": "us-east-1",
    "cloudwatch.namespace.name": CW_NAMESPACE,
    "cloudwatch.metrics.exclude": "QueueTotalCapacity",
    "cloudwatch.metrics.initial.delay.ms": "5000",
    "cloudwatch.metrics.period.ms": "5000",
}


def log(msg):
    print(f"[e2e {datetime.datetime.now().strftime('%H:%M:%S')}] {msg}", flush=True)


# Errors that mean "service not reachable / not ready yet" and are retried by poll().
# Anything else (bad JSON, KeyError, AssertionError, ...) fails immediately.
TRANSIENT_ERRORS = (
    requests.ConnectionError,
    requests.Timeout,
    requests.HTTPError,
    # Base classes: ConnectionError covers EndpointConnectionError and
    # ConnectTimeoutError; HTTPClientError covers ReadTimeoutError and
    # ConnectionClosedError.
    botocore.exceptions.ConnectionError,
    botocore.exceptions.HTTPClientError,
    botocore.exceptions.ClientError,
    psycopg.OperationalError,
)


def poll(fn, timeout_s, interval_s, description):
    """Call fn until it returns a truthy value; return that value.

    Only TRANSIENT_ERRORS are treated as "not yet" (the last one is reported);
    any other exception propagates immediately. `description` may be a string
    or a zero-argument callable, evaluated when the timeout message is built.
    """
    deadline = time.monotonic() + timeout_s
    last_error = None
    while True:
        try:
            result = fn()
            if result:
                return result
        except TRANSIENT_ERRORS as e:
            last_error = e
        if time.monotonic() >= deadline:
            desc = description() if callable(description) else description
            suffix = f" (last error: {last_error!r})" if last_error else ""
            raise AssertionError(f"Timed out after {timeout_s}s waiting for: {desc}{suffix}")
        time.sleep(interval_s)


# --- phase helpers -----------------------------------------------------------

def plugin_loaded():
    resp = requests.get(f"{CONNECT_URL}/connector-plugins", timeout=10)
    resp.raise_for_status()
    return any(p.get("class") == CONNECTOR_CLASS for p in resp.json())


def store_db_secret():
    sm = boto3.client("secretsmanager", endpoint_url=AWS_ENDPOINT_URL, region_name=AWS_REGION)
    secret = json.dumps(DB_CREDENTIALS)
    try:
        sm.create_secret(Name=DB_SECRET_NAME, SecretString=secret)
    except sm.exceptions.ResourceExistsException:
        sm.put_secret_value(SecretId=DB_SECRET_NAME, SecretString=secret)
    return True


def create_connector():
    resp = requests.put(
        f"{CONNECT_URL}/connectors/{CONNECTOR_NAME}/config",
        json=CONNECTOR_CONFIG,
        timeout=30,
    )
    if resp.status_code not in (200, 201):
        raise AssertionError(f"Creating connector failed: HTTP {resp.status_code}: {resp.text}")


def connector_status():
    resp = requests.get(f"{CONNECT_URL}/connectors/{CONNECTOR_NAME}/status", timeout=10)
    resp.raise_for_status()
    return resp.json()


def states(status):
    """(connector state, task 0 state or None)."""
    task0 = next((t for t in status.get("tasks", []) if t.get("id") == 0), None)
    return status.get("connector", {}).get("state"), (task0 or {}).get("state")


def connector_running():
    status = connector_status()
    connector = status.get("connector", {})
    if connector.get("state") == "FAILED":
        raise AssertionError(f"Connector FAILED:\n{connector.get('trace', '<no trace>')}")
    tasks = {t["id"]: t for t in status.get("tasks", [])}
    task0 = tasks.get(0)
    if task0 and task0.get("state") == "FAILED":
        raise AssertionError(f"Task 0 FAILED:\n{task0.get('trace', '<no trace>')}")
    return connector.get("state") == "RUNNING" and task0 is not None and task0.get("state") == "RUNNING"


def wait_running():
    poll(connector_running, 120, 2, "connector and task 0 RUNNING")
    log("connector and task 0 are RUNNING")


def insert_rows(emails):
    with psycopg.connect(PG_DSN, autocommit=True) as conn:
        with conn.cursor() as cur:
            for email in emails:
                cur.execute("INSERT INTO public.customers (name, email) VALUES (%s, %s)", ("e2e", email))
    log(f"inserted {len(emails)} row(s): {emails}")


def consume_created_emails(expected, timeout_s):
    consumer = Consumer({
        "bootstrap.servers": KAFKA_BOOTSTRAP,
        "group.id": f"e2e-tester-{uuid.uuid4().hex}",
        "auto.offset.reset": "earliest",
        "enable.auto.commit": False,
    })
    consumer.subscribe([TOPIC])
    seen = set()
    try:
        def all_seen():
            msg = consumer.poll(1.0)
            if msg is None:
                return expected <= seen
            if msg.error():
                # e.g. UNKNOWN_TOPIC_OR_PART before the first event creates the topic
                log(f"consumer: {msg.error()}")
                return False
            if msg.value() is None:
                return expected <= seen
            value = json.loads(msg.value())
            if value.get("op") == "c":
                email = (value.get("after") or {}).get("email")
                if email:
                    seen.add(email)
            return expected <= seen

        poll(all_seen, timeout_s, 0,
             lambda: f"create events on {TOPIC} for {sorted(expected)} (seen: {sorted(seen)})")
    finally:
        consumer.close()
    log(f"consumed create events for {sorted(expected)}")


def cloudwatch_client():
    return boto3.client("cloudwatch", endpoint_url=AWS_ENDPOINT_URL, region_name=AWS_REGION)


def check_cloudwatch():
    cw = cloudwatch_client()

    def metric_names(**kwargs):
        names = set()
        for page in cw.get_paginator("list_metrics").paginate(Namespace=CW_NAMESPACE, **kwargs):
            names.update(m["MetricName"] for m in page.get("Metrics", []))
        return names

    poll(
        lambda: "TotalNumberOfCreateEventsSeen" in metric_names(Dimensions=CW_DIMENSIONS),
        90, 3,
        f"metric TotalNumberOfCreateEventsSeen in CloudWatch namespace {CW_NAMESPACE} "
        f"with dimensions {CW_DIMENSIONS}",
    )
    log("TotalNumberOfCreateEventsSeen is listed in CloudWatch")

    def create_events_max_ge_3():
        now = datetime.datetime.now(datetime.timezone.utc)
        resp = cw.get_metric_statistics(
            Namespace=CW_NAMESPACE,
            MetricName="TotalNumberOfCreateEventsSeen",
            Dimensions=CW_DIMENSIONS,
            StartTime=now - datetime.timedelta(minutes=15),
            EndTime=now + datetime.timedelta(minutes=1),
            Period=60,
            Statistics=["Maximum"],
        )
        return any(dp.get("Maximum", 0) >= 3 for dp in resp.get("Datapoints", []))

    poll(create_events_max_ge_3, 60, 3, "TotalNumberOfCreateEventsSeen Maximum >= 3 in CloudWatch")
    log("TotalNumberOfCreateEventsSeen Maximum >= 3")

    all_names = metric_names()
    # Positive control: a sibling Streaming metric that is not excluded must be present,
    # so that the absence check below is meaningful.
    streaming_names = metric_names(Dimensions=CW_DIMENSIONS)
    if "QueueRemainingCapacity" not in streaming_names:
        raise AssertionError(
            f"Positive control failed: QueueRemainingCapacity not found in {CW_NAMESPACE} "
            f"with dimensions {CW_DIMENSIONS} (metrics: {sorted(streaming_names)})"
        )
    if "QueueTotalCapacity" in all_names:
        raise AssertionError(
            f"QueueTotalCapacity found in namespace {CW_NAMESPACE} although it is excluded "
            f"via cloudwatch.metrics.exclude (metrics: {sorted(all_names)})"
        )
    log(f"QueueTotalCapacity correctly absent (metrics: {sorted(all_names)})")


def restart_connector():
    resp = requests.post(
        f"{CONNECT_URL}/connectors/{CONNECTOR_NAME}/restart",
        params={"includeTasks": "true"},
        timeout=30,
    )
    if resp.status_code not in (200, 202, 204):
        raise AssertionError(f"Restart failed: HTTP {resp.status_code}: {resp.text}")
    log(f"restart requested (HTTP {resp.status_code}): {resp.text}")


def wait_restart_observed(timeout_s=20):
    """Poll /status quickly until the connector or task 0 leaves RUNNING."""
    observed = []

    def left_running():
        conn_state, task_state = states(connector_status())
        if (conn_state, task_state) not in observed:
            observed.append((conn_state, task_state))
        return conn_state != "RUNNING" or task_state != "RUNNING"

    poll(left_running, timeout_s, 0.05,
         lambda: "connector or task 0 to leave RUNNING after restart "
                 f"(observed (connector, task0) states: {observed})")
    log(f"restart observed (states seen: {observed})")


def connect_kafka_version():
    resp = requests.get(f"{CONNECT_URL}/", timeout=10)
    resp.raise_for_status()
    return resp.json().get("version", "unknown")


def main():
    log(f"phase 1: waiting for plugin {CONNECTOR_CLASS}")
    poll(plugin_loaded, 120, 2, f"connector plugin {CONNECTOR_CLASS} listed by GET /connector-plugins")
    log("plugin loaded")
    poll(store_db_secret, 60, 2, f"storing the database credentials in Secrets Manager secret {DB_SECRET_NAME}")
    log(f"database credentials stored in Secrets Manager secret {DB_SECRET_NAME}")

    log("phase 2: creating connector")
    create_connector()

    log("phase 3: waiting for RUNNING")
    wait_running()

    run_id = uuid.uuid4().hex[:8]
    emails = [f"e2e-{run_id}-{i}@example.com" for i in range(3)]
    log("phase 4: inserting rows")
    insert_rows(emails)

    log("phase 5: consuming change events")
    consume_created_emails(set(emails), 60)

    log("phase 6: checking CloudWatch metrics")
    check_cloudwatch()

    log("phase 7: restarting connector")
    restart_connector()
    wait_restart_observed()
    wait_running()
    restart_email = f"e2e-{run_id}-restart@example.com"
    insert_rows([restart_email])
    consume_created_emails({restart_email}, 60)

    print(f"E2E PASSED (kafka {connect_kafka_version()})", flush=True)


if __name__ == "__main__":
    try:
        main()
    except AssertionError as e:
        print(f"E2E FAILED: {e}", flush=True)
        sys.exit(1)
    except Exception as e:  # noqa: BLE001
        print(f"E2E FAILED with unexpected error: {e!r}", flush=True)
        sys.exit(1)
    sys.exit(0)
