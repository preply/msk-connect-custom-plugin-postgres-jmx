# End-to-end test

Runs the plugin in a real Kafka Connect worker and checks the whole path:
Postgres → Debezium (this plugin) → Kafka, plus JMX metrics → CloudWatch
(emulated by [MiniStack](https://github.com/ministackorg/ministack)).

The worker loads the plugin ZIP, as MSK Connect does, and resolves the
connector's database credentials from Secrets Manager (also MiniStack) through
the ZIP's config provider, with the worker settings from the main README.

Like the MSK Connect worker, the e2e worker has an AWS SDK HTTP client on its
own classpath: `apache-client` and its dependencies, from
`./gradlew prepareE2eWorkerLibs` (`build/e2e-worker-libs/`, added through
`CLASSPATH`). A plugin that can't load that client's service registration fails
the test at worker startup, as it would on MSK Connect.

## Running

Requires Docker with Compose v2.

```bash
./gradlew e2eTestKafka3   # Kafka version from e2e.kafka3.version in gradle.properties
./gradlew e2eTestKafka4   # Kafka version from e2e.kafka4.version
./gradlew e2eTest         # both
```

Use `./gradlew e2eTest --continue` to run both versions even if the first one fails.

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
./gradlew prepareE2ePlugin prepareE2eWorkerLibs
cd e2e
KAFKA_VERSION=3.9.2 \
CONNECTOR_CLASS=com.preply.kafka.connect.debezium.postgres.metrics.DebeziumPostgresMetricsConnector \
  docker compose -p e2e-kafka3 up --build
# ...when done:
KAFKA_VERSION=3.9.2 CONNECTOR_CLASS=x docker compose -p e2e-kafka3 down -v
```
