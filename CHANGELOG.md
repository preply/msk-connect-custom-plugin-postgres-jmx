# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [Unreleased]

### Fixed

- On MSK Connect, a worker that uses the plugin ZIP's Secrets Manager config provider no longer stops at startup with `ServiceConfigurationError: software.amazon.awssdk.http.SdkHttpService: software.amazon.awssdk.http.apache.ApacheSdkHttpService not a subtype`. The MSK Connect worker classpath has an AWS SDK `apache-client`; the plugin JAR now has its own copy, so Kafka Connect loads that class from the plugin. The SDK still uses `apache5-client`.

### Changed

- The end-to-end test adds an AWS SDK `apache-client` to the Kafka Connect worker's own classpath, as on MSK Connect.

## [1.1.0] - 2026-12-15

### Added

- A custom plugin ZIP (`./gradlew pluginZip`, attached to releases): the plugin JAR plus the Confluent Secrets Provider for AWS 1.4.8, for connectors that use `${secretsmanager:...}`. It adds only the jars the plugin JAR lacks, with the same AWS SDK versions, and no runtime-provided libraries or second AWS SDK HTTP client. `verifyPluginZip` (part of `check`) enforces this.
- `scripts/upload-plugin.sh` uploads a release's ZIP (or a local one) to S3. It checks the SHA-256, never overwrites an existing object, and verifies the upload.

### Changed

- The end-to-end test loads the plugin ZIP and reads the connector's database credentials from Secrets Manager (MiniStack).

## [1.0.0] - 2026-12-09

### Changed

- Build moved from Maven to Gradle (Kotlin DSL); the output is a single plugin JAR (about 14 MB, was about 60 MB with the Glue converter).
- **Breaking:** package and connector class renamed from `com.preply.msk.debezium.postgres.connect` to `com.preply.kafka.connect.debezium.postgres.metrics`. Update `connector.class` in connector configurations.
- Debezium upgraded from 3.0.8.Final to 3.7.1.Final. Debezium 3.7 itself supports PostgreSQL 14 to 18. Tested on Kafka Connect 3.9.2 and 4.4.0.
- **Breaking:** the minimum supported PostgreSQL version is now 16 (was 12). Debezium 3.7 itself supports PostgreSQL 14 to 18, but this project only tests (end-to-end on `postgres:16.16`) and supports 16 and later. Users on PostgreSQL 14 or 15 are no longer covered or tested.
- `cloudwatch.region` is documented as required.
- The build now runs on JDK 25 (was 21); the plugin bytecode still targets Java 17.

### Removed

- **Breaking:** the AWS Glue Schema Registry converter (`AWSKafkaAvroConverter`).
- The bundled Confluent Secrets Provider for AWS. Add a config provider plugin yourself if you use `${secretsmanager:...}`.
- Unused AWS SDK modules and other unused dependencies.

### Added

- `cloudwatch.metrics.initial.delay.ms` and `cloudwatch.metrics.period.ms` settings.
- Docker Compose end-to-end test suite (`./gradlew e2eTest`).
- GitHub Actions CI, release workflow and Dependabot; Spotless, Checkstyle and SpotBugs checks.

### Fixed

- The metrics exporter no longer stops permanently after one failed run.
- `cloudwatch.metrics.exclude` now exports all metrics except the excluded ones (previously it exported nothing).
- The metrics exporter closes its JMX connection after every run, also when the run fails (previously each failed run leaked a connection).
