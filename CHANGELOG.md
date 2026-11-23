# Changelog

All notable changes to this project are documented in this file.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/).

## [1.0.0] - Unreleased

### Changed

- Build moved from Maven to Gradle (Kotlin DSL); the output is a single plugin JAR (about 14 MB, was about 60 MB with the Glue converter).
- **Breaking:** package and connector class renamed from `com.preply.msk.debezium.postgres.connect` to `com.preply.kafka.connect.debezium.postgres.metrics`. Update `connector.class` in connector configurations.
- Debezium upgraded from 3.0.8.Final to 3.7.1.Final. The minimum supported PostgreSQL version is now 14 (was 12). Tested on Kafka Connect 3.9.2 and 4.4.0.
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
