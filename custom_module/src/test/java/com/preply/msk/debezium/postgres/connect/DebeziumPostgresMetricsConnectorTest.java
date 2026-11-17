package com.preply.msk.debezium.postgres.connect;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertThrows;

class DebeziumPostgresMetricsConnectorTest {

    @Test
    void startFailsWhenCloudWatchRegionIsMissing() {
        DebeziumPostgresMetricsConnector connector = new DebeziumPostgresMetricsConnector();

        // Validation happens before any JMX server or scheduler is started,
        // so this is safe to run without a JVM-wide side effect.
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> connector.start(Map.of(Configuration.DATABASE_SERVER_NAME_KEY, "debezium")));

        org.junit.jupiter.api.Assertions.assertTrue(
                ex.getMessage().contains(Configuration.CW_REGION_KEY));
    }
}
