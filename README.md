# Custom Debezium PostgreSQL Connector with JMX Metrics Export

## Overview

This project provides a custom Debezium PostgreSQL connector plugin for Amazon MSK Connect that exports JMX metrics to Amazon CloudWatch. It extends the standard Debezium PostgreSQL connector with the ability to monitor connector performance and health through JMX metrics.

This is basically a carbon copy of the [Debezium MySQL connector](https://github.com/aws-samples/msk-connect-custom-plugin-jmx/tree/2.7) from AWS, but adapted to work with PostgreSQL.

It is based on the current latest stable version of Debezium PostgreSQL connector (3.0.8.Final), which supports PostgreSQL 12 and later. See [the official release page](https://debezium.io/releases/3.0/) for more information.

## Use Case

Amazon MSK Connect is a feature of Amazon MSK that allows you to run fully managed Apache Kafka Connect workloads on AWS. It simplifies the deployment, monitoring, and automatic scaling of connectors that transfer data between Apache Kafka clusters and external systems such as databases, file systems, and search indices.

![Architecture Diagram](./docs/assets/principal-diagram.png)

While MSK Connect provides a range of built-in connectors for popular data sources and sinks, it currently [does not support exporting JMX metrics natively](https://repost.aws/questions/QUP1QhkrzgQguOKJsOvTVQ8g/msk-connect-exposing-connector-specific-metrics). This custom plugin addresses that limitation by enabling you to export JMX metrics from the Debezium PostgreSQL connector to Amazon CloudWatch, ensuring comprehensive monitoring and observability for your CDC pipelines.

## Solution Architecture

The custom connector monitors PostgreSQL databases and captures row-level changes by reading the PostgreSQL WAL logs, streaming them as change events to Kafka topics in Amazon MSK. The connector also exports JMX metrics to Amazon CloudWatch for monitoring. This custom plugin also has the [Confluent Secrets Provider for AWS](https://confluentinc.github.io/csid-secrets-providers/guides/plugins/aws_secrets/) as a dependency, which allows you to externalize sensitive information like database credentials in AWS Secrets Manager.

![Custom Plugin Architecture](./docs/assets/custom-plugin-diagram.png)

The Debezium PostgreSQL connector [provides two types of metrics](https://debezium.io/documentation/reference/3.0/connectors/postgresql.html#postgresql-monitoring):

1. **Snapshot metrics** - Information about connector operation while performing a snapshot
2. **Streaming metrics** - Information about connector operation when capturing changes and streaming events

This custom plugin exports these metrics to CloudWatch, allowing you to monitor the health and performance of your connector. Notice, that only numerical metrics are exported to CloudWatch. The full list of available metrics can be found in the [`DebeziumMetricsSet.java`](./src/main/java/com/preply/msk/debezium/postgres/connect/DebeziumMetricsSet.java) file.

## Implementation Details

This project is built on top of debezium-connector-postgres-3.0.8.Final and includes:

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

- Java 11 or later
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

## Local Testing

A self-contained Docker environment in `local-test/` runs the built plugin end to end against real services, with no AWS account needed:

| Component | Image | Notes |
|-----------|-------|-------|
| PostgreSQL 18 | `postgres:18` | `wal_level=logical`, published on host port **5433** |
| Kafka (KRaft, single node) | `apache/kafka:3.8.1` | |
| Kafka Connect | `apache/kafka:3.8.1` | loads the plugin built from this repo (Debezium 3.0.8) |
| CloudWatch | `localstack/localstack:3.8` | receives the metrics exported by the plugin |

### Prerequisites

- Docker (running) and Docker Compose v2
- Maven and Java (to build the plugin), `openssl` and `keytool` (to generate test certificates)
- Free host ports: 5433, 8083, 4566

### Running the tests

```
make test
```

This builds the plugin, starts the stack, runs the end-to-end checks and exits non-zero if any fail. A full run takes about 4 minutes, mostly the 60s initial delay before the plugin first exports metrics (plus image pulls on the first run).

The checks cover:

1. Postgres is version 18 with `wal_level=logical`
2. Kafka Connect discovers the custom connector class
3. The connector and its task reach `RUNNING`
4. The plugin's `start()` ran (JMX server started, config logged)
5. A pre-existing row is snapshotted to Kafka (`op=r`)
6. Live `INSERT`, `UPDATE` and `DELETE` in Postgres produce `c`, `u` and `d` events in Kafka
7. The Debezium replication slot is active
8. JMX metrics reach CloudWatch (LocalStack) under namespace `MSK_Connect`

### Reading the results

Everything is written to `local-test/results/`:

| File | Content |
|------|---------|
| `test-run.log` | Full output. Each `[DB]` SQL statement is followed by the `[KAFKA EVENT]` records it produced |
| `kafka-events.jsonl` | Raw events consumed from `localtest.public.customers` |
| `connect.log` | Kafka Connect logs, including the plugin's JMX and CloudWatch lines |
| `summary.txt` | Passed / failed counts |

Example of the evidence in `test-run.log`:

```
[DB]    INSERT INTO public.customers (name, email) VALUES ('alice', 'alice@example.com')
[KAFKA EVENT] topic=localtest.public.customers {"id":2} | {"id":2,"name":"alice",...,"__op":"c",...}
```

### Other make targets

| Target | Purpose |
|--------|---------|
| `make build` | Build the plugin with Maven and unpack it into `local-test/plugins/` |
| `make up` | Start the stack and leave it running |
| `make register` | (Re)register the connector from `local-test/connector.json` |
| `make logs` | Follow Kafka Connect logs |
| `make down` | Stop the stack and remove its volumes |
| `make clean` | `down`, then remove results, the unpacked plugin and test certificates |

To rerun only the checks against a running stack: `bash local-test/tests/run_tests.sh`. If it fails at connector registration, run `make down && make up` first, because a leftover replication slot from a previous run can interfere. To change the CloudWatch wait (default 100s): `CW_WAIT_SECONDS=150 make test`.

To explore by hand, once the stack is up and the connector is registered:

```
docker compose -f local-test/docker-compose.yml exec postgres psql -U postgres -d testdb
curl -s localhost:8083/connectors/localtest-postgres/status
docker compose -f local-test/docker-compose.yml exec kafka /opt/kafka/bin/kafka-console-consumer.sh \
  --bootstrap-server localhost:9092 --topic localtest.public.customers --from-beginning
```

### Design notes

- Kafka Connect 3.8.1 is used because Debezium 3.0.8's `CloudEventsConverter` fails to initialise on Kafka Connect 3.9.
- The pinned AWS SDK versions cannot override the CloudWatch endpoint. Inside the Docker network, `monitoring.us-east-1.amazonaws.com` is aliased to an nginx TLS proxy in front of LocalStack, and the Connect JVM trusts a throwaway certificate generated by `local-test/gen-certs.sh`. Nothing is sent to real AWS.
- Plugin versions are not modified by the test setup. It tests whatever `custom_module/pom.xml` builds.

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

More information on the Debezium PostgreSQL Connector metrics is available in [the official documentation](https://debezium.io/documentation/reference/3.0/connectors/postgresql.html#postgresql-monitoring). The connector exports the following metrics:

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
