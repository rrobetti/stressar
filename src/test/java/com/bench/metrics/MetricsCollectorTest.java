package com.bench.metrics;

import com.bench.report.HistogramAggregator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.Assert.assertEquals;

public class MetricsCollectorTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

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

    @Test
    public void snapshotsAndResetsRemainConsistentDuringConcurrentRecording() throws Exception {
        MetricsCollector collector = new MetricsCollector();
        int workers = 4;
        int operations = 4000;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> tasks = new ArrayList<>();
        try {
            for (int i = 0; i < workers; i++) {
                tasks.add(executor.submit(() -> {
                    start.await();
                    for (int n = 0; n < operations; n++) {
                        collector.recordAttempt();
                        if ((n & 1) == 0) collector.recordSuccess(1_000_000);
                        else collector.recordError("failure", "message", 2_000_000);
                    }
                    return null;
                }));
            }
            start.countDown();
            long attempts = 0;
            long successes = 0;
            long errors = 0;
            do {
                MetricsSnapshot snapshot = collector.getSnapshotAndReset();
                attempts += snapshot.getAttemptedRequests();
                successes += snapshot.getCompletedRequests();
                errors += snapshot.getErrors();
                assertEquals(snapshot.getCompletedRequests(), snapshot.copyLatencyHistogram().getTotalCount());
                assertEquals(snapshot.getErrors(),
                        snapshot.getErrorsByType().values().stream().mapToLong(Long::longValue).sum());
                if (snapshot.getCompletedRequests() > 0) assertEquals(1.0, snapshot.getMean(), 0.01);
                if (snapshot.getErrors() > 0) assertEquals(2.0, snapshot.getMeanFailed(), 0.01);
            } while (tasks.stream().anyMatch(task -> !task.isDone()));
            for (Future<?> task : tasks) task.get();
            MetricsSnapshot last = collector.getSnapshotAndReset();
            attempts += last.getAttemptedRequests();
            successes += last.getCompletedRequests();
            errors += last.getErrors();
            assertEquals(workers * operations, attempts);
            assertEquals(workers * operations / 2, successes);
            assertEquals(workers * operations / 2, errors);
            assertEquals(last.getCompletedRequests(), last.copyLatencyHistogram().getTotalCount());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    public void capturedHistogramIsUnaffectedByLaterUpdatesAndReset() throws Exception {
        MetricsCollector collector = new MetricsCollector();
        collector.recordSuccess(1_000_000);
        MetricsSnapshot snapshot = collector.getSnapshot();
        collector.recordSuccess(2_000_000);
        collector.reset();
        assertEquals(1, snapshot.getCompletedRequests());
        assertEquals(1, snapshot.copyLatencyHistogram().getTotalCount());
        assertEquals(1.0, snapshot.getMean(), 0.01);
        Path log = temp.newFile("snapshot.hlog").toPath();
        LatencyRecorder.exportHistogramToLog(snapshot.copyLatencyHistogram(), log.toString(), snapshot.getStartTimeMs());
        assertEquals(snapshot.getCompletedRequests(), HistogramAggregator.aggregateHistogramLogs(
                Collections.singletonList(log), Collections.singletonList(snapshot.getCompletedRequests())).getTotalCount());
    }
}
