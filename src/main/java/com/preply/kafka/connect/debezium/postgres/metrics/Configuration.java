package com.preply.kafka.connect.debezium.postgres.metrics;

public final class Configuration {
  private Configuration() {}

  public static final String CONNECT_JMX_PORT_KEY = "connect.jmx.port";

  public static final String DATABASE_SERVER_NAME_KEY = "topic.prefix";

  public static final String CW_NAMESPACE_KEY = "cloudwatch.namespace.name";

  public static final String CW_REGION_KEY = "cloudwatch.region";

  public static final String CW_METRICS_INCLUDE = "cloudwatch.metrics.include";

  public static final String CW_METRICS_EXCLUDE = "cloudwatch.metrics.exclude";

  public static final String CW_METRICS_INITIAL_DELAY_MS_KEY =
      "cloudwatch.metrics.initial.delay.ms";

  public static final String CW_METRICS_PERIOD_MS_KEY = "cloudwatch.metrics.period.ms";

  public static final String DEFAULT_CW_NAMESPACE = "MSK_Connect";

  public static final int DEFAULT_JMX_PORT = 1098;

  public static final long SCHEDULER_INITIAL_DELAY = 60000;

  public static final long SCHEDULER_PERIOD = 15000;

  public static final String JMX_URL_TEMPLATE =
      "service:jmx:rmi://localhost/jndi/rmi://localhost:%d/jmxrmi";

  public static final String STREAMING_MBEAN_OBJECT_NAME_TEMPLATE =
      "debezium.postgres:type=connector-metrics,context=streaming,server=%s";

  public static final String SNAPSHOT_MBEAN_OBJECT_NAME_TEMPLATE =
      "debezium.postgres:type=connector-metrics,context=snapshot,server=%s";
}
