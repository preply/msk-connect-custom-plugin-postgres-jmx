package com.preply.msk.debezium.postgres.connect;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Assumptions;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Verifies the local PostgreSQL container (see docker-compose.yml) is configured
 * the way the Debezium connector needs: logical WAL and a usable replication slot.
 *
 * Skipped unless PG_URL, PG_USER and PG_PASSWORD are set (the Makefile sets them).
 */
class PostgresReplicationConfigTest {

    private static final String PG_URL = System.getenv("PG_URL");
    private static final String PG_USER = System.getenv().getOrDefault("PG_USER", "postgres");
    private static final String PG_PASSWORD = System.getenv().getOrDefault("PG_PASSWORD", "postgres");

    @Test
    void walLevelIsLogical() throws Exception {
        Assumptions.assumeTrue(PG_URL != null && !PG_URL.isBlank(), "PG_URL not set; skipping");
        try (Connection c = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SHOW wal_level")) {
            assertTrue(rs.next());
            assertEquals("logical", rs.getString(1));
        }
    }

    @Test
    void serverIsPostgres14OrNewer() throws Exception {
        Assumptions.assumeTrue(PG_URL != null && !PG_URL.isBlank(), "PG_URL not set; skipping");
        try (Connection c = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
             Statement s = c.createStatement();
             ResultSet rs = s.executeQuery("SHOW server_version_num")) {
            assertTrue(rs.next());
            // Debezium 3.7 supports PostgreSQL 14 through 18.
            assertTrue(Integer.parseInt(rs.getString(1)) >= 140000, "PostgreSQL >= 14 required");
        }
    }

    @Test
    void replicationSlotCanBeCreatedAndDropped() throws Exception {
        Assumptions.assumeTrue(PG_URL != null && !PG_URL.isBlank(), "PG_URL not set; skipping");
        String slot = "msk_connect_test_slot";
        try (Connection c = DriverManager.getConnection(PG_URL, PG_USER, PG_PASSWORD);
             Statement s = c.createStatement()) {
            s.execute("SELECT pg_create_logical_replication_slot('" + slot + "', 'pgoutput')");
            s.execute("SELECT pg_drop_replication_slot('" + slot + "')");
        }
    }
}
