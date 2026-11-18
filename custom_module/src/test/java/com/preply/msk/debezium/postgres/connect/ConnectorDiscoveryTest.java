package com.preply.msk.debezium.postgres.connect;

import org.apache.kafka.connect.source.SourceConnector;
import org.junit.jupiter.api.Test;

import java.util.ServiceLoader;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Kafka Connect finds connectors through META-INF/services. If the registration
 * file is missing or points at the wrong class, MSK Connect and the local worker
 * will not list the plugin, so check it explicitly.
 */
class ConnectorDiscoveryTest {

    @Test
    void connectorIsRegisteredAsSourceConnector() {
        boolean found = ServiceLoader.load(SourceConnector.class).stream()
                .map(ServiceLoader.Provider::type)
                .anyMatch(DebeziumPostgresMetricsConnector.class::equals);

        assertTrue(found, "DebeziumPostgresMetricsConnector is not registered in META-INF/services");
    }
}
