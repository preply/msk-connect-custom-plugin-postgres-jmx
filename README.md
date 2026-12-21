# Custom Debezium PostgreSQL Connector with JMX Metrics Export

## Overview

This project provides a custom Debezium PostgreSQL connector plugin for Amazon MSK Connect that exports JMX metrics to Amazon CloudWatch. It extends the standard Debezium PostgreSQL connector with the ability to monitor connector performance and health through JMX metrics.

This project is inspired by the [Debezium MySQL connector](https://github.com/aws-samples/msk-connect-custom-plugin-jmx/tree/2.7) from AWS, but it is adapted to work with PostgreSQL.

## Supported Versions

| Component | Version |
|-----------|---------|
| Debezium PostgreSQL connector | 3.7.1.Final |
| Kafka Connect (tested in e2e) | 3.9.2 and 4.4.0 (compiled against the 4.4.0 API) |
| PostgreSQL | 16 or later (e2e runs 16.16) |
| AWS SDK for Java v2 | 2.60.0 |
| Confluent Secrets Provider for AWS (plugin ZIP only) | 1.4.8 |

Debezium 3.7 itself supports PostgreSQL 14 to 18, but this project only tests and supports PostgreSQL 16 and later. PostgreSQL 14 and 15 may still work with Debezium, but are not tested here. See [the Debezium releases page](https://debezium.io/releases/) for more information.

## Breaking Changes in 1.0.0

- The connector class moved to a new package. Replace `com.preply.msk.debezium.postgres.connect.DebeziumPostgresMetricsConnector` with `com.preply.kafka.connect.debezium.postgres.metrics.DebeziumPostgresMetricsConnector` in your connector configuration.
- The AWS Glue Schema Registry converter (`AWSKafkaAvroConverter`) is no longer bundled.
- The Confluent Secrets Provider for AWS is no longer bundled (see [Externalizing Secrets](#externalizing-secrets-with-aws-secrets-manager)).
- Debezium was upgraded from 3.0.8.Final to 3.7.1.Final, which supports PostgreSQL 14 to 18. This project's minimum supported PostgreSQL version is 16; versions 14 and 15 are no longer tested or supported here.
- `cloudwatch.region` is required.

See the [CHANGELOG](./CHANGELOG.md) for details.

## Use Case

Amazon MSK Connect is a feature of Amazon MSK that allows you to run fully managed Apache Kafka Connect workloads on AWS. It simplifies the deployment, monitoring, and automatic scaling of connectors that transfer data between Apache Kafka clusters and external systems such as databases, file systems, and search indices.

![Architecture Diagram](./docs/assets/principal-diagram.png)

While MSK Connect provides a range of built-in connectors for popular data sources and sinks, it currently [does not support exporting JMX metrics natively](https://repost.aws/questions/QUP1QhkrzgQguOKJsOvTVQ8g/msk-connect-exposing-connector-specific-metrics). This custom plugin addresses that limitation by enabling you to export JMX metrics from the Debezium PostgreSQL connector to Amazon CloudWatch, ensuring comprehensive monitoring and observability for your CDC pipelines.

## Solution Architecture

The custom connector monitors PostgreSQL databases and captures row-level changes by reading the PostgreSQL WAL logs, streaming them as change events to Kafka topics in Amazon MSK. The connector also exports JMX metrics to Amazon CloudWatch for monitoring.
![Custom Plugin Architecture](./docs/assets/custom-plugin-diagram.png)

The Debezium PostgreSQL connector [provides two types of metrics](https://debezium.io/documentation/reference/3.7/connectors/postgresql.html#postgresql-monitoring):

1. **Snapshot metrics** - Information about connector operation while performing a snapshot
2. **Streaming metrics** - Information about connector operation when capturing changes and streaming events

This custom plugin exports these metrics to CloudWatch, allowing you to monitor the health and performance of your connector. Notice, that only numerical metrics are exported to CloudWatch. The full list of available metrics can be found in the [`DebeziumMetricSet.java`](./src/main/java/com/preply/kafka/connect/debezium/postgres/metrics/DebeziumMetricSet.java) file.

## Implementation Details

This project is built on top of debezium-connector-postgres-3.7.1.Final and includes:

1. A custom connector class that wraps the Debezium PostgreSQL connector
and is intended to be used with Amazon MSK Connect.
2. JMX registry setup and management within the connector worker
3. JMX metrics export to Amazon CloudWatch
4. Scheduled execution of the metrics exporter

The final artifact is a single shaded JAR (about 14 MB) that contains the connector, Debezium and the CloudWatch client. MSK Connect accepts a JAR file directly as a custom plugin.

## Configuration Properties

The connector supports the following additional configuration properties:

| Property | Description | Default |
|----------|-------------|---------|
| `connect.jmx.port` | Local JMX port | 1098 |
| `cloudwatch.namespace.name` | AWS CloudWatch metrics custom namespace name | MSK_Connect |
| `cloudwatch.region` | AWS CloudWatch region. **Required**: without it the connector fails to start (`NullPointerException: region must not be null`), because the exporter cannot build its CloudWatch client | - |
| `cloudwatch.metrics.include` | Comma-separated list of regex patterns for metrics to include | - |
| `cloudwatch.metrics.exclude` | Comma-separated list of regex patterns for metrics to exclude. All other metrics are exported | - |
| `cloudwatch.metrics.initial.delay.ms` | Delay before the first export, in milliseconds | 60000 |
| `cloudwatch.metrics.period.ms` | Interval between exports, in milliseconds | 15000 |

When neither `cloudwatch.metrics.include` nor `cloudwatch.metrics.exclude` is specified, all metrics are exported to CloudWatch. If both are set, `cloudwatch.metrics.include` wins and `cloudwatch.metrics.exclude` is ignored.

## Building the Project

### Prerequisites

- JDK 17 or later to start the Gradle wrapper. Gradle itself runs on JDK 25 (see `gradle/gradle-daemon-jvm.properties`): it uses an installed JDK 25 or downloads one automatically. The plugin is still compiled for Java 17 bytecode.
- Docker (only for the end-to-end test)

### Build Steps

1. Clone the repository:
   ```
   git clone https://github.com/preply/msk-connect-custom-plugin-postgres-jmx.git
   cd msk-connect-custom-plugin-postgres-jmx
   ```

2. Build the project:
   ```
   ./gradlew build
   ```

3. The build makes two artifacts. Each can be used as a custom plugin in MSK Connect, and each release has both.
   - `build/libs/msk-connect-debezium-postgres-jmx-<version>.jar`: the plugin alone.
   - `build/distributions/msk-connect-debezium-postgres-jmx-<version>.zip` (`./gradlew pluginZip`): the plugin JAR plus the [Confluent Secrets Provider for AWS](https://confluentinc.github.io/csid-secrets-providers/guides/plugins/aws_secrets/), for connectors that read credentials with `${secretsmanager:...}` (see [Externalizing Secrets](#externalizing-secrets-with-aws-secrets-manager)).

   The ZIP adds only the provider jars that the plugin JAR doesn't already contain. The AWS SDK BOM gives the provider the same SDK versions as the JAR. The ZIP has no Kafka, logging or Jackson libraries, which the Kafka Connect runtime provides, and no AWS SDK HTTP client outside the plugin JAR. `verifyPluginZip`, part of `./gradlew check`, enforces all three.

   The plugin JAR has two AWS SDK HTTP clients: `apache5-client`, which the SDK uses, and `apache-client`. The MSK Connect worker classpath has its own AWS SDK, and its `apache-client` registers `software.amazon.awssdk.http.apache.ApacheSdkHttpService`. Kafka Connect loads `software.amazon.awssdk` classes from the plugin first, so the plugin needs its own copy of that class. Without it, building an SDK client fails with `ServiceConfigurationError: ... ApacheSdkHttpService not a subtype`; with the ZIP's config provider, the worker stops at startup.

## Local End-to-End Test

`./gradlew e2eTest` starts Postgres, Kafka and Kafka Connect with the plugin ZIP in Docker Compose. The connector reads its database credentials from an emulated Secrets Manager, and the test checks that change events reach Kafka and metrics reach an emulated CloudWatch. It requires Docker. See [e2e/README.md](./e2e/README.md).

## Deploying the Custom Plugin

1. Upload the plugin to an S3 bucket. For the ZIP, `scripts/upload-plugin.sh` takes a release tag (or a local ZIP), checks the release asset's SHA-256, never overwrites an existing object, and verifies the upload. It needs the AWS CLI and, for a tag, the GitHub CLI:
   ```
   AWS_PROFILE=<profile> scripts/upload-plugin.sh v<version> s3://your-bucket/
   ```
   For the JAR alone:
   ```
   aws s3 cp build/libs/msk-connect-debezium-postgres-jmx-<version>.jar s3://your-bucket/
   ```

2. In the Amazon MSK console, navigate to the MSK Connect section and choose "Custom plugins".

3. Click "Create custom plugin", browse to the S3 bucket where you uploaded the JAR file, and select it.

4. Enter a name for the plugin (e.g., "custom-debezium-postgres-connector-plugin") and optionally add a description.

5. Click "Create custom plugin".

## Creating a Connector with the Custom Plugin

1. In the MSK Connect section of the MSK console, choose "Connectors" and click "Create connector".

2. Select your custom plugin from the list and click "Next".

3. Enter a name and description for the connector.

4. Select your MSK cluster and authentication method.

5. Configure the connector with the following properties (adjust the example as needed):

   ```
   connector.class=com.preply.kafka.connect.debezium.postgres.metrics.DebeziumPostgresMetricsConnector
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

6. Complete the connector creation process by following the remaining steps in the wizard.

You can also use IaC tools like Terraform or CloudFormation to automate the deployment of the connector with the custom plugin.

### Externalizing Secrets with AWS Secrets Manager

The plugin JAR does not bundle a config provider; the plugin ZIP does (the [Confluent Secrets Provider for AWS](https://confluentinc.github.io/csid-secrets-providers/guides/plugins/aws_secrets/)). To use `${secretsmanager:...}` references as in the example above, create the custom plugin from the ZIP, and add the necessary Worker Configuration:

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

## Known Issues

When a connector is restarted within the same Connect worker, an `ERROR` such as `ObjID already in use` or `jmxrmi AlreadyBound` is logged by the JMX registry setup. It does not stop the connector: the restart phase of the e2e test checks that the connector keeps streaming change events after a restart. The e2e test does not check the metrics export after the restart.

## Troubleshooting

If you encounter issues with the connector:

1. Check the connector logs in CloudWatch Logs.
2. Verify that the connector has the necessary permissions to access PostgreSQL and publish to CloudWatch.
3. If you're using a Secrets Manager config provider, ensure that the connector has the necessary IAM permissions to access the secret.
4. If you have network connectivity issues, ensure that either the connector (and the MSK cluster) are located in private subnets, or that VPC endpoints for CloudWatch and Secrets Manager are configured.

## License

This project is licensed under the MIT License - see the LICENSE file for details.

## Contributing

Contributions are welcome! Please feel free to submit a Pull Request. See the [CONTRIBUTING.md](./CONTRIBUTING.md) file for more information.
