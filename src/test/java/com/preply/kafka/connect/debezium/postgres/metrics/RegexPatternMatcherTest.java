package com.preply.kafka.connect.debezium.postgres.metrics;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegexPatternMatcherTest {

    private static void load(Map<String, String> props) {
        new DebeziumPostgresMetricsConnector().loadMetricsConfiguration(props);
    }

    @Test
    void noFiltersMatchesEverything() {
        load(Map.of());
        assertTrue(RegexPatternMatcher.isMatch("QueueTotalCapacity"));
    }

    @Test
    void includeListMatchesOnlyListed() {
        load(Map.of("cloudwatch.metrics.include", "MilliSecondsBehindSource,TotalNumberOf.*"));
        assertTrue(RegexPatternMatcher.isMatch("MilliSecondsBehindSource"));
        assertTrue(RegexPatternMatcher.isMatch("TotalNumberOfEventsSeen"));
        assertFalse(RegexPatternMatcher.isMatch("QueueTotalCapacity"));
    }

    @Test
    void excludeListRejectsListed() {
        load(Map.of("cloudwatch.metrics.exclude", "QueueTotalCapacity"));
        assertFalse(RegexPatternMatcher.isMatch("QueueTotalCapacity"));
        assertTrue(RegexPatternMatcher.isMatch("MilliSecondsBehindSource"));
    }

    @Test
    void includeListWithMultiplePatterns() {
        load(Map.of("cloudwatch.metrics.include", "A,B"));
        assertTrue(RegexPatternMatcher.isMatch("B"));
        assertFalse(RegexPatternMatcher.isMatch("C"));
    }

    @Test
    void excludeListWithMultiplePatterns() {
        load(Map.of("cloudwatch.metrics.exclude", "A,B"));
        assertFalse(RegexPatternMatcher.isMatch("B"));
        assertTrue(RegexPatternMatcher.isMatch("C"));
    }
}
