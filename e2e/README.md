# End-to-end test

Runs the plugin in a real Kafka Connect worker and checks the whole path:
Postgres → Debezium (this plugin) → Kafka, plus JMX metrics → CloudWatch
(emulated by [MiniStack](https://github.com/ministackorg/ministack)).

The worker loads the plugin ZIP, as MSK Connect does, and resolves the
connector's database credentials from Secrets Manager (also MiniStack) through
the ZIP's config provider, with the worker settings from the main README.

## Running

Requires Docker with Compose v2.

```bash
./gradlew e2eTestKafka3   # Kafka version from e2e.kafka3.version in gradle.properties
./gradlew e2eTestKafka4   # Kafka version from e2e.kafka4.version
./gradlew e2eTest         # both
```

Use `./gradlew e2eTest --continue` to run both versions even if the first one fails.

On Apple M4 and later Macs, the JDK in `apache/kafka:3.7.2` (Temurin 21.0.5) crashes at
startup with `SIGILL`; CI (amd64) isn't affected. To run it locally, add an
`e2e/docker-compose.override.yml` (Compose reads it next to `docker-compose.yml`) and don't commit it:

```yaml
services:
  kafka:
    environment:
      JAVA_TOOL_OPTIONS: -XX:UseSVE=0
  connect:
    environment:
      JAVA_TOOL_OPTIONS: -XX:UseSVE=0
```

The tasks are not part of `check`. Each one builds the plugin ZIP, unpacks it into
`build/e2e-plugin/`, and runs `docker compose -p e2e-kafka<N> up --build` in this
directory. The `tester` container's exit code decides the result. On success it
prints `E2E PASSED (kafka <version>)`. On failure it prints `E2E FAILED: <reason>`.

After the run, whether it passed or failed, Gradle prints the last 300 lines of
the Connect worker log and runs `docker compose -p e2e-kafka<N> down -v`.

No ports are published to the host, so the two Kafka-version projects can run in
parallel.

## Debugging

The output is prefixed with the service name (`tester-1`, `connect-1`, ...).
To look at a stack while it is still running (for example, from another
terminal during a long poll):

```bash
docker compose -p e2e-kafka3 ps
docker compose -p e2e-kafka3 logs -f connect
docker compose -p e2e-kafka3 exec connect wget -qO- http://localhost:8083/connectors/e2e-postgres/status
docker compose -p e2e-kafka3 exec postgres psql -U postgres -d inventory -c 'select * from customers'
docker compose -p e2e-kafka3 exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic e2e.public.customers --from-beginning
```

To run the stack by hand and keep it up after the tester exits:

```bash
./gradlew prepareE2ePlugin
cd e2e
KAFKA_VERSION=3.7.2 \
CONNECTOR_CLASS=com.preply.kafka.connect.debezium.postgres.metrics.DebeziumPostgresMetricsConnector \
  docker compose -p e2e-kafka3 up --build
# ...when done:
KAFKA_VERSION=3.7.2 CONNECTOR_CLASS=x docker compose -p e2e-kafka3 down -v
```
