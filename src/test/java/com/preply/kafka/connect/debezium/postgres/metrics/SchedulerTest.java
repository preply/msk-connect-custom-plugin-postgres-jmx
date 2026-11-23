package com.preply.kafka.connect.debezium.postgres.metrics;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SchedulerTest {

    @Test
    void keepsRunningAfterTaskThrows() throws InterruptedException {
        AtomicInteger calls = new AtomicInteger();
        CountDownLatch latch = new CountDownLatch(3);
        Runnable r = () -> {
            int n = calls.incrementAndGet();
            latch.countDown();
            if (n == 1) {
                throw new RuntimeException("boom");
            }
        };
        new Scheduler().schedule(r, 0, 10);
        assertTrue(latch.await(2, TimeUnit.SECONDS));
    }
}
