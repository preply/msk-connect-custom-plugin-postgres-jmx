package com.preply.msk.debezium.postgres.connect;

import java.util.Set;
import java.util.regex.Pattern;

public class RegexPatternMatcher {

    public static boolean isMatch(String condition){
        Set<Pattern> patterns = DebeziumPostgresMetricsConnector.getMetricList();
        if (patterns.isEmpty()) {
            return true;
        }
        for (Pattern pattern : patterns) {
            if (pattern.matcher(condition).matches()) {
                return DebeziumPostgresMetricsConnector.isIncludeMetricOption();
            }
        }
        return !DebeziumPostgresMetricsConnector.isIncludeMetricOption();
    }
}
