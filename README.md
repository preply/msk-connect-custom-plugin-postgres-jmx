# Custom Debezium PostgreSQL Connector with JMX Metrics Export

## Overview

This project provides a custom Debezium PostgreSQL connector plugin for Amazon MSK Connect that exports JMX metrics to Amazon CloudWatch. It extends the standard Debezium PostgreSQL connector with the ability to monitor connector performance and health through JMX metrics.

This is basically a carbon copy of the [Debezium MySQL connector](https://github.com/aws-samples/msk-connect-custom-plugin-jmx/tree/2.7) from AWS, but adapted to work with PostgreSQL.

It is based on the Debezium PostgreSQL connector 3.7.1.Final, which supports PostgreSQL 14 through 18. See [the official release page](https://debezium.io/releases/3.7/) for more information.

## Use Case

Amazon MSK Connect is a feature of Amazon MSK that allows you to run fully managed Apache Kafka Connect workloads on AWS. It simplifies the deployment, monitoring, and automatic scaling of connectors that transfer data between Apache Kafka clusters and external systems such as databases, file systems, and search indices.

![Architecture Diagram](./docs/assets/principal-diagram.png)

While MSK Connect provides a range of built-in connectors for popular data sources and sinks, it currently [does not support exporting JMX metrics natively](https://repost.aws/questions/QUP1QhkrzgQguOKJsOvTVQ8g/msk-connect-exposing-connector-specific-metrics). This custom plugin addresses that limitation by enabling you to export JMX metrics from the Debezium PostgreSQL connector to Amazon CloudWatch, ensuring comprehensive monitoring and observability for your CDC pipelines.

## Solution Architecture

The custom connector monitors PostgreSQL databases and captures row-level changes by reading the PostgreSQL WAL logs, streaming them as change events to Kafka topics in Amazon MSK. The connector also exports JMX metrics to Amazon CloudWatch for monitoring. This custom plugin also has the [Confluent Secrets Provider for AWS](https://confluentinc.github.io/csid-secrets-providers/guides/plugins/aws_secrets/) as a dependency, which allows you to externalize sensitive information like database credentials in AWS Secrets Manager.

![Custom Plugin Architecture](./docs/assets/custom-plugin-diagram.png)

The Debezium PostgreSQL connector [provides two types of metrics](https://debezium.io/documentation/reference/3.7/connectors/postgresql.html#postgresql-monitoring):

1. **Snapshot metrics** - Information about connector operation while performing a snapshot
2. **Streaming metrics** - Information about connector operation when capturing changes and streaming events

This custom plugin exports these metrics to CloudWatch, allowing you to monitor the health and performance of your connector. Notice, that only numerical metrics are exported to CloudWatch. The full list of available metrics can be found in the [`DebeziumMetricsSet.java`](./src/main/java/com/preply/msk/debezium/postgres/connect/DebeziumMetricsSet.java) file.

## Implementation Details

This project is built on top of debezium-connector-postgres-3.7.1.Final and includes:

1. A custom module that integrates with the Debezium PostgreSQL connector
and is intended to be used with Amazon MSK Connect.
2. JMX registry setup and management within the connector worker
3. JMX metrics export to Amazon CloudWatch
4. Scheduled execution of the metrics exporter

The final artifact is built using Maven and packaged as a ZIP file (one of the formats that MSK Connect supports for custom plugins). The ZIP file contains:

- The uber JAR of the custom connector with all dependencies
- [Confluent Secrets Provider for AWS](https://confluentinc.github.io/csid-secrets-providers/guides/plugins/aws_secrets/) JAR with its dependencies

## Configuration Properties

The connector supports the following additional configuration properties:

| Property | Description | Default |
|----------|-------------|---------|
| `connect.jmx.port` | Local JMX port | 1098 |
| `cloudwatch.namespace.name` | AWS CloudWatch metrics custom namespace name | MSK_Connect |
| `cloudwatch.region` | AWS CloudWatch region | - |
| `cloudwatch.metrics.include` | Comma-separated list of regex patterns for metrics to include | - |
| `cloudwatch.metrics.exclude` | Comma-separated list of regex patterns for metrics to exclude | - |

When neither `cloudwatch.metrics.include` nor `cloudwatch.metrics.exclude` is specified, all metrics are exported to CloudWatch.

## Building the Project

### Prerequisites

- Java 17 or later
- Maven 3.6 or later
- AWS account with appropriate permissions

### Build Steps

1. Clone the repository:
   ```
   git clone https://github.com/preply/msk-connect-custom-plugin-postgres-jmx.git
   cd msk-connect-custom-plugin-postgres-jmx
   ```

2. Build the project:
   ```
   mvn clean package
   ```

   This will:
   - Compile the code
   - Download the MSK config providers JAR
   - Create a fat JAR with all dependencies
   - Download the Confluent Secrets Provider for AWS ZIP, extract it, and include the JAR in the final ZIP
   - Package everything into a ZIP file in the `plugin/` directory in the project root

3. The resulting ZIP file (`plugin/custom-debezium-postgres-connector-plugin-0.0.1-SNAPSHOT.zip`) can be used as a custom plugin in MSK Connect.

## Testing

The local test environment runs everything in Docker, so you don't need a local JDK or Maven. It consists of:

- `docker-compose.yml`:
  - `postgres`: PostgreSQL 18 with `wal_level=logical`, so Debezium's `pgoutput` plugin works.
  - `kafka`: a single-node Kafka 3.9 broker (KRaft, no ZooKeeper).
  - `connect`: a Kafka Connect worker with the custom connector plugin loaded.
  - `events`: a console consumer that prints Debezium change events (demo profile).
  - `maven`: a Maven 3.9 / Java 17 container used to build and test (tools profile).
- `Makefile`: wraps the Compose commands.
- `connect/`: Connect worker config, the connector config, and the demo table.
- `scripts/e2e.sh`: the end-to-end check.

### Requirements

- Docker with Docker Compose v2 (`docker compose version`)
- `make`, `curl`, and `unzip` on the host

### Commands

| Command | What it does |
|---------|--------------|
| `make up` | Starts PostgreSQL only |
| `make stack-up` | Starts PostgreSQL, Kafka and Kafka Connect |
| `make build` | Runs `mvn clean package` in the container and writes the plugin ZIP to `plugin/` |
| `make plugin` | Unpacks the plugin ZIP into `build/connect-plugins/` for Kafka Connect |
| `make test` | Runs the unit and integration tests, then the end-to-end Kafka check, and prints the results |
| `make e2e` | Starts the stack, registers the connector, and checks that change events reach Kafka |
| `make demo` | Runs `make e2e`, then starts the `events` consumer so events print in its logs |
| `make events` | Follows the `events` consumer logs |
| `make down` | Stops the containers |
| `make clean` | Stops the containers, deletes volumes, `custom_module/target/` and `build/` |
| `make logs` | Tails PostgreSQL, Kafka and Connect logs |

### Demo: watch Debezium events in the logs

```
make demo
make events
```

`make demo` registers the connector and inserts three rows into `public.customers`. The `events` service then prints each change event, one per line, as `key<TAB>value`:

```
{"id":1}	{"before":null,"after":{"id":1,"name":"Ada","email":"ada@example.com"},"source":{"version":"3.7.1.Final","connector":"postgresql","name":"local", ...},"op":"c", ...}
```

The topic is `local.public.customers` (`topic.prefix=local`). To produce more events, insert, update or delete rows in `public.customers` and watch the consumer log:

```
docker compose exec postgres psql -U postgres -d connector_test \
  -c "UPDATE public.customers SET email='new@example.com' WHERE id=1;"
```

To change the connector configuration, edit `connect/connector.json` and run `make e2e` again. The script deletes and re-registers the connector.

### Ports

| Service | Host port (default) | Override |
|---------|---------------------|----------|
| PostgreSQL | 55432 | `PG_PORT` |
| Kafka | 9092 | `KAFKA_PORT` |
| Kafka Connect REST | 8083 | `CONNECT_PORT` |

PostgreSQL uses 55432 by default so it doesn't clash with a PostgreSQL instance already running on your machine.

### Running the tests

```
make test
```

The output ends with a Maven summary such as:

```
[INFO] Tests run: 5, Failures: 0, Errors: 0, Skipped: 0
[INFO] BUILD SUCCESS
```

Exit status is non-zero when any test fails, so `make test` can be used in CI.

The suite contains:

- `DebeziumPostgresMetricsConnectorTest`: checks that the connector rejects a configuration without `cloudwatch.region`. This check runs before any JMX server or scheduler is started.
- `ConnectorDiscoveryTest`: checks that the connector is registered in `META-INF/services`, so Kafka Connect and MSK Connect can find it.
- `PostgresReplicationConfigTest`: connects to the container and checks that `wal_level` is `logical`, the server is PostgreSQL 14 or newer, and a logical replication slot can be created and dropped. These tests are skipped when `PG_URL` is not set, so a plain `mvn test` outside Docker still passes.

### Configuration

- **Host port:** PostgreSQL is published on host port `55432` by default. Set `PG_PORT` to change it, for example `PG_PORT=5433 make test`. The default is not 5432 so it doesn't clash with a PostgreSQL instance already running on your machine.
- **PostgreSQL version:** set `PG_VERSION` (default `18`). Debezium 3.7 supports 14 through 18, so you can check the connector against other supported versions:

  ```
  PG_VERSION=14 make clean test
  ```

- **Credentials:** the container uses `postgres` / `postgres` and database `connector_test`. These are for local use only.

### Troubleshooting

- `Bind for 0.0.0.0:55432 failed: port is already allocated`: another process uses the port. Run `PG_PORT=<free port> make test`.
- `make test` fails with a PostgreSQL startup error after you change `PG_VERSION`: the data volume was created by a different major version. Run `make clean` and then `make test`.
- The connector goes to `FAILED` with `NoSuchFieldError ... SdkSystemSetting`: the Glue schema-registry converter bundles an older AWS SDK core that clashes with the connector's SDK. `make plugin` leaves that JAR out of the local plugin directory for this reason. The plugin ZIP itself still contains it.

## Deploying the Custom Plugin

1. Upload the ZIP file to an S3 bucket:
   ```
   aws s3 cp plugin/custom-debezium-postgres-connector-plugin-0.0.1-SNAPSHOT.zip s3://your-bucket/
   ```

2. In the Amazon MSK console, navigate to the MSK Connect section and choose "Custom plugins".

3. Click "Create custom plugin", browse to the S3 bucket where you uploaded the ZIP file, and select it.

4. Enter a name for the plugin (e.g., "custom-debezium-postgres-connector-plugin") and optionally add a description.

5. Click "Create custom plugin".

## Creating a Connector with the Custom Plugin

1. In the MSK Connect section of the MSK console, choose "Connectors" and click "Create connector".

2. Select your custom plugin from the list and click "Next".

3. Enter a name and description for the connector.

4. Select your MSK cluster and authentication method.

5. Configure the connector with the following properties (adjust the example as needed):

   ```
   connector.class=com.preply.msk.debezium.postgres.connect.DebeziumPostgresMetricsConnector
   message.key.columns=public.my_table:id
   transforms.unwrap.delete.handling.mode=rewrite
   tasks.max=1
   transforms=unwrap
   schema.include.list=public
   topic.heartbeat.prefix=debezium_heartbeat
   topic.prefix=debezium
   decimal.handling.mode=double
   heartbeat.action.query=insert into db_connection_test (id, comment) values (1, 'test') on conflict(id) do update set comment='test';
   transforms.unwrap.drop.tombstones=false
   poll.interval.ms=100
   signal.data.collection=public.debezium_signal
   transforms.unwrap.type=io.debezium.transforms.ExtractNewRecordState
   publication.autocreate.mode=filtered
   database.hostname=my-rds.q1w2e3r4t5y6.<region>.rds.amazonaws.com
   database.port=5432
   database.dbname=my_db
   database.user=${secretsmanager:my-rds-credentials:username}
   database.password=${secretsmanager:my-rds-credentials:password}
   heartbeat.interval.ms=60000
   plugin.name=pgoutput
   transforms.unwrap.add.fields=op,table,lsn,source.ts_ms
   table.include.list=public.test_table
   snapshot.mode=initial

   connect.jmx.port=1098
   cloudwatch.namespace.name=MSK_Connect
   cloudwatch.region=<Your CloudWatch Region>
   cloudwatch.metrics.include=MilliSecondsBehindSource
   ```

7. If you're using the Secrets Manager integration, you also need to add the necessary Worker Configuration:

   ```
   offset.storage.topic = debezium_worker_offsets
   offset.storage.replication.factor = -1

   key.converter = org.apache.kafka.connect.storage.StringConverter
   key.converter.schemas.enable = false
   value.converter = org.apache.kafka.connect.json.JsonConverter
   value.converter.schemas.enable = false

   config.providers = secretsmanager
   config.providers.secretsmanager.class=io.confluent.csid.config.provider.aws.SecretsManagerConfigProvider
   config.providers.secretsmanager.param.aws.region = <Your AWS Region>
   ```

6. Complete the connector creation process by following the remaining steps in the wizard.

You can also use IaC tools like Terraform or CloudFormation to automate the deployment of the connector with the custom plugin.

## Monitoring with CloudWatch

Once your connector is running, you can view the exported metrics in Amazon CloudWatch:

1. Open the CloudWatch console and navigate to "Metrics" > "All metrics".
2. Under "Custom namespaces", select the namespace you configured (default: "MSK_Connect").
3. You should see dimensions for your connector, such as "DBServerName".
4. Select the metrics you want to view and create dashboards or alarms as needed.

![CloudWatch Metrics Example](./docs/assets/example-metric.png)

## Available Metrics

More information on the Debezium PostgreSQL Connector metrics is available in [the official documentation](https://debezium.io/documentation/reference/3.7/connectors/postgresql.html#postgresql-monitoring). The connector exports the following metrics:

### Streaming Metrics

- CurrentQueueSizeInBytes
- MaxQueueSizeInBytes
- MilliSecondsBehindSource
- MilliSecondsSinceLastEvent
- NumberOfCommittedTransactions
- NumberOfEventsFiltered
- QueueRemainingCapacity
- QueueTotalCapacity
- TotalNumberOfCreateEventsSeen
- TotalNumberOfDeleteEventsSeen
- TotalNumberOfEventsSeen
- TotalNumberOfUpdateEventsSeen

### Snapshot Metrics

- CurrentQueueSizeInBytes
- MaxQueueSizeInBytes
- MilliSecondsSinceLastEvent
- NumberOfEventsFiltered
- QueueRemainingCapacity
- QueueTotalCapacity
- RemainingTableCount
- SnapshotDurationInSeconds
- SnapshotPausedDurationInSeconds
- TotalNumberOfEventsSeen
- TotalTableCount

## Troubleshooting

If you encounter issues with the connector:

1. Check the connector logs in CloudWatch Logs.
2. Verify that the connector has the necessary permissions to access PostgreSQL and publish to CloudWatch.
3. If you're using the Secrets Manager, ensure that the connector has the necessary IAM permissions to access the secret.
4. If you have network connectivity issues, ensure that either the connector (and the MSK cluster) are located in private subnets, or that VPC endpoints for CloudWatch and Secrets Manager are configured.

## License

This project is licensed under the MIT License - see the LICENSE file for details.

## Contributing

Contributions are welcome! Please feel free to submit a Pull Request. See the [CONTRIBUTING.md](./CONTRIBUTING.md) file for more information.
