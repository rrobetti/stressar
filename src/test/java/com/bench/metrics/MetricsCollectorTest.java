package com.bench.metrics;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;

public class MetricsCollectorTest {

    @Test
    public void recordsConcurrentErrorsWithoutLosingTypesOrCounts() throws Exception {
        MetricsCollector collector = new MetricsCollector();
        int workers = 8;
        int errorsPerWorker = 1000;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                final String type = "error-" + i;
                tasks.add(executor.submit(() -> {
                    start.await();
                    for (int n = 0; n < errorsPerWorker; n++) collector.recordError(type);
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> task : tasks) task.get();
            MetricsSnapshot snapshot = collector.getSnapshot();
            assertEquals(workers * errorsPerWorker, snapshot.getErrors());
            assertEquals(workers, snapshot.getErrorsByType().size());
            for (long count : snapshot.getErrorsByType().values()) assertEquals(errorsPerWorker, count);
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void testTracksSuccessfulFailedAndTotalLatencyMeans() {
        MetricsCollector collector = new MetricsCollector();

        collector.recordSuccess(10_000_000L);  // 10ms
        collector.recordSuccess(30_000_000L);  // 30ms
        collector.recordError("RuntimeException", "boom", 50_000_000L);  // 50ms

        MetricsSnapshot snapshot = collector.getSnapshot();

        assertEquals(2L, snapshot.getCompletedRequests());
        assertEquals(1L, snapshot.getErrors());
        assertEquals(20.0, snapshot.getMean(), 0.5);
        assertEquals(50.0, snapshot.getMeanFailed(), 0.5);
        assertEquals(30.0, snapshot.getMeanTotal(), 0.5);
    }
}
