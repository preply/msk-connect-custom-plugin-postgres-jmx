package com.preply.kafka.connect.debezium.postgres.metrics;

public interface Configuration {
  String CONNECT_JMX_PORT_KEY = "connect.jmx.port";

  String DATABASE_SERVER_NAME_KEY = "topic.prefix";

  String CW_NAMESPACE_KEY = "cloudwatch.namespace.name";

  String CW_REGION_KEY = "cloudwatch.region";

  String CW_METRICS_INCLUDE = "cloudwatch.metrics.include";

  String CW_METRICS_EXCLUDE = "cloudwatch.metrics.exclude";

  String CW_METRICS_INITIAL_DELAY_MS_KEY = "cloudwatch.metrics.initial.delay.ms";

  String CW_METRICS_PERIOD_MS_KEY = "cloudwatch.metrics.period.ms";

  String DEFAULT_CW_NAMESPACE = "MSK_Connect";

  int DEFAULT_JMX_PORT = 1098;

  long SCHEDULER_INITIAL_DELAY = 60000;

  long SCHEDULER_PERIOD = 15000;

  String JMX_URL_TEMPLATE = "service:jmx:rmi://localhost/jndi/rmi://localhost:%d/jmxrmi";

  String STREAMING_MBEAN_OBJECT_NAME_TEMPLATE =
      "debezium.postgres:type=connector-metrics,context=streaming,server=%s";

  String SNAPSHOT_MBEAN_OBJECT_NAME_TEMPLATE =
      "debezium.postgres:type=connector-metrics,context=snapshot,server=%s";
}
