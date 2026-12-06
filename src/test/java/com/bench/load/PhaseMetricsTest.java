package com.bench.load;

import com.bench.metrics.MetricsCollector;
import com.bench.metrics.MetricsSnapshot;
import com.bench.workloads.GroupedWorkload;
import com.bench.workloads.Workload;
import org.junit.Test;

import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class PhaseMetricsTest {
    @Test
    public void closedLoopKeepsCrossingFailureOutOfMeasurement() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(1);
        CountDownLatch releaseSecond = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        class GroupedPhaseWorkload extends Workload implements GroupedWorkload {
            GroupedPhaseWorkload() { super(null, 42, 1, 1, false, 1); }

            @Override
            public void execute(Consumer<String> selection) throws SQLException {
                selection.accept("read");
                execute();
            }

            @Override
            public void execute() throws SQLException {
                if (calls.incrementAndGet() == 1) {
                    firstStarted.countDown();
                    await(releaseFirst);
                    throw new SQLException("warmup failure");
                }
                secondStarted.countDown();
                await(releaseSecond);
            }

            @Override
            public String getName() {
                return "phase-test";
            }
        }
        Workload workload = new GroupedPhaseWorkload();
        MetricsCollector warmup = new MetricsCollector();
        MetricsCollector warmupInterval = new MetricsCollector();
        ClosedLoopLoadGenerator generator = new ClosedLoopLoadGenerator(workload, warmup, warmupInterval, 1);
        AtomicReference<Throwable> stopError = new AtomicReference<>();
        Thread stopper = null;
        try {
            generator.start();
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            LoadGenerator.MetricsEpoch warmupPhase = generator.currentMetrics();
            generator.beginMeasurement();
            releaseFirst.countDown();
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
            stopper = stopAsync(generator, stopError);
            awaitStopping(generator);
            releaseSecond.countDown();
            stopper.join(3000);
            assertTrue("stop must finish", !stopper.isAlive());
            assertNull(stopError.get());
            assertCounts(warmup.getSnapshot(), 1, 0, 1);
            assertCounts(warmupInterval.getSnapshot(), 1, 0, 1);
            assertCounts(generator.currentMetrics().cumulative.getSnapshot(), 1, 1, 0);
            assertCounts(generator.currentMetrics().interval.getSnapshotAndReset(), 1, 1, 0);
            assertCounts(warmupPhase.groups.get("read").getSnapshot(), 1, 0, 1);
            assertCounts(generator.currentMetrics().groups.get("read").getSnapshot(), 1, 1, 0);
            assertEquals(1, generator.currentMetrics().cumulative.getSnapshot().copyLatencyHistogram().getTotalCount());
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            if (stopper != null) stopper.join(3000);
            generator.stop();
        }
    }

    @Test
    public void openLoopKeepsQueuedWarmupWorkOutOfMeasurement() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger hookCalls = new AtomicInteger();
        class GroupedQueueWorkload extends Workload implements GroupedWorkload {
            GroupedQueueWorkload() { super(null, 42, 1, 1, false, 1); }

            @Override
            public void execute(Consumer<String> selection) throws SQLException {
                selection.accept("read");
                execute();
            }

            @Override
            public void execute() throws SQLException {
                if (calls.incrementAndGet() == 1) {
                    firstStarted.countDown();
                    await(release);
                    throw new SQLException("warmup failure");
                }
            }

            @Override
            public String getName() {
                return "queue-phase-test";
            }
        }
        Workload workload = new GroupedQueueWorkload();
        MetricsCollector warmup = new MetricsCollector();
        MetricsCollector warmupInterval = new MetricsCollector();
        TrueOpenLoopLoadGenerator generator = new TrueOpenLoopLoadGenerator(
                workload, warmup, warmupInterval, 1000, 1, 2000, 1) {
            @Override
            protected void executeWorkload() {
                hookCalls.incrementAndGet();
                super.executeWorkload();
            }
        };
        AtomicReference<Throwable> stopError = new AtomicReference<>();
        Thread stopper = null;
        try {
            generator.start();
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (generator.getPendingOps() == 0 && System.nanoTime() < deadline) Thread.sleep(2);
            assertEquals(1, generator.getPendingOps());
            LoadGenerator.MetricsEpoch warmupPhase = generator.currentMetrics();
            generator.beginMeasurement();
            stopper = stopAsync(generator, stopError);
            awaitStopping(generator);
            release.countDown();
            stopper.join(3000);
            assertTrue("stop must finish", !stopper.isAlive());
            assertNull(stopError.get());
            MetricsSnapshot warmupResult = warmup.getSnapshot();
            assertTrue(warmupResult.getCompletedRequests() >= 1);
            assertEquals(1, warmupResult.getErrors());
            assertEquals(warmupResult.getCompletedRequests() + 1, warmupResult.getAttemptedRequests());
            assertCounts(warmupInterval.getSnapshot(), warmupResult.getAttemptedRequests(),
                    warmupResult.getCompletedRequests(), 1);
            MetricsSnapshot measured = generator.currentMetrics().cumulative.getSnapshot();
            assertEquals(0, measured.getErrors());
            assertEquals(measured.getAttemptedRequests(), measured.getCompletedRequests());
            MetricsSnapshot interval = generator.currentMetrics().interval.getSnapshotAndReset();
            assertCounts(interval, measured.getAttemptedRequests(), measured.getCompletedRequests(), 0);
            assertCounts(warmupPhase.groups.get("read").getSnapshot(), warmupResult.getAttemptedRequests(),
                    warmupResult.getCompletedRequests(), 1);
            MetricsCollector measuredGroup = generator.currentMetrics().groups.get("read");
            if (measuredGroup != null)
                assertCounts(measuredGroup.getSnapshot(), measured.getAttemptedRequests(), measured.getCompletedRequests(), 0);
            else assertEquals(0, measured.getAttemptedRequests());
            assertEquals(warmupResult.getAttemptedRequests(), warmupPhase.dispatch.startedOps.get());
            assertTrue(warmupPhase.dispatch.workerQueueDelayNanos.get() > 0);
            assertEquals(measured.getAttemptedRequests(), generator.getStartedOps());
            assertEquals(measured.getAttemptedRequests() + generator.getRejectedOps(),
                    generator.getAttemptedOps());
            assertEquals(calls.get(), hookCalls.get());
        } finally {
            release.countDown();
            if (stopper != null) stopper.join(3000);
            generator.stop();
        }
    }

    @Test
    public void shutdownReportsWarmupWorkStillActiveAndCancelled() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Workload workload = new Workload(null, 42, 1, 1, false, 1) {
            @Override
            public void execute() {
                firstStarted.countDown();
                boolean interrupted = false;
                while (true) {
                    try {
                        release.await();
                        break;
                    } catch (InterruptedException e) {
                        interrupted = true;
                    }
                }
                if (interrupted) Thread.currentThread().interrupt();
            }

            @Override
            public String getName() {
                return "warmup-shutdown-test";
            }
        };
        TrueOpenLoopLoadGenerator generator = new TrueOpenLoopLoadGenerator(
                workload, new MetricsCollector(), new MetricsCollector(), 1000, 1, 10, 1);
        try {
            generator.start();
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (generator.getPendingOps() == 0 && System.nanoTime() < deadline) Thread.sleep(2);
            assertEquals(1, generator.getPendingOps());
            generator.beginMeasurement();
            generator.stop();
            assertEquals(1, generator.getCancelledQueuedOps());
            assertEquals(1, generator.getIncompleteActiveOps());
            assertEquals(0, generator.getStartedOps());
        } finally {
            release.countDown();
            generator.stop();
        }
    }

    private static void await(CountDownLatch latch) throws SQLException {
        try {
            if (!latch.await(3, TimeUnit.SECONDS)) throw new SQLException("test timed out");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLException(e);
        }
    }

    private static Thread stopAsync(LoadGenerator generator, AtomicReference<Throwable> error) {
        Thread thread = new Thread(() -> {
            try {
                generator.stop();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                error.set(e);
            }
        });
        thread.start();
        return thread;
    }

    private static void awaitStopping(LoadGenerator generator) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
        while (!generator.stopping.get() && System.nanoTime() < deadline) Thread.sleep(1);
        assertTrue(generator.stopping.get());
    }

    private static void assertCounts(MetricsSnapshot snapshot, long attempts, long successes, long errors) {
        assertEquals(attempts, snapshot.getAttemptedRequests());
        assertEquals(successes, snapshot.getCompletedRequests());
        assertEquals(errors, snapshot.getErrors());
    }
}
