package com.preply.kafka.connect.debezium.postgres.metrics;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

public final class DebeziumMetricSet {

  private DebeziumMetricSet() {}

  protected static Set<String> getStreamingMetrics() {

    Set<String> metricsSet = new HashSet<>();
    metricsSet.add("MilliSecondsSinceLastEvent");
    metricsSet.add("TotalNumberOfEventsSeen");
    metricsSet.add("NumberOfEventsFiltered");
    metricsSet.add("QueueTotalCapacity");
    metricsSet.add("QueueRemainingCapacity");
    metricsSet.add("MilliSecondsBehindSource");
    metricsSet.add("NumberOfCommittedTransactions");
    metricsSet.add("TotalNumberOfCreateEventsSeen");
    metricsSet.add("TotalNumberOfUpdateEventsSeen");
    metricsSet.add("TotalNumberOfDeleteEventsSeen");
    metricsSet.add("MaxQueueSizeInBytes");
    metricsSet.add("CurrentQueueSizeInBytes");

    return Collections.unmodifiableSet(metricsSet);
  }

  protected static Set<String> getSnapshotMetrics() {

    Set<String> metricsSet = new HashSet<>();
    metricsSet.add("MilliSecondsSinceLastEvent");
    metricsSet.add("TotalNumberOfEventsSeen");
    metricsSet.add("NumberOfEventsFiltered");
    metricsSet.add("QueueTotalCapacity");
    metricsSet.add("QueueRemainingCapacity");
    metricsSet.add("TotalTableCount");
    metricsSet.add("RemainingTableCount");
    metricsSet.add("SnapshotDurationInSeconds");
    metricsSet.add("SnapshotPausedDurationInSeconds");
    metricsSet.add("MaxQueueSizeInBytes");
    metricsSet.add("CurrentQueueSizeInBytes");

    return Collections.unmodifiableSet(metricsSet);
  }
}
