package com.preply.kafka.connect.debezium.postgres.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class DebeziumPostgresMetricsConnectorTest {

  @Test
  void getLongPropertyReturnsDefaultWhenAbsent() {
    assertEquals(42L, DebeziumPostgresMetricsConnector.getLongProperty(Map.of(), "k", 42L));
  }

  @Test
  void getLongPropertyParsesValue() {
    assertEquals(
        5000L, DebeziumPostgresMetricsConnector.getLongProperty(Map.of("k", "5000"), "k", 42L));
  }
}
