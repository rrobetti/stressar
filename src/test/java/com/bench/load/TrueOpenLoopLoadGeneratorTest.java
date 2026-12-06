package com.bench.load;

import com.bench.metrics.MetricsCollector;
import com.bench.workloads.Workload;
import org.junit.Test;

import java.sql.SQLException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Unit tests for {@link TrueOpenLoopLoadGenerator#autoSizeWorkers(int, int, int)}.
 *
 * <p>The worker pool size is derived from Little's Law over the
 * connection-acquisition timeout (the per-request latency ceiling), so that
 * the open-loop dispatcher can absorb the worst latency the SUT is permitted
 * to produce without silently queuing operations behind a too-small worker
 * pool.
 */
public class TrueOpenLoopLoadGeneratorTest {

    @Test
    public void autoSizeAppliesLittlesLawWithHeadroom() {
        // 100 rps × 30 s timeout = 3000 in-flight floor; +10% headroom -> 3300,
        // then clamped at AUTO_SIZE_CAP = 2000.
        int sized = TrueOpenLoopLoadGenerator.autoSizeWorkers(100, 30_000, 0);
        assertEquals("clamped at AUTO_SIZE_CAP", TrueOpenLoopLoadGenerator.AUTO_SIZE_CAP, sized);
    }

    @Test
    public void autoSizeForLowRpsBelowCap() {
        // 10 rps × 30 s = 300; +10% headroom -> 330; below cap, above min.
        int sized = TrueOpenLoopLoadGenerator.autoSizeWorkers(10, 30_000, 0);
        assertEquals(330, sized);
    }

    @Test
    public void autoSizeForShortTimeoutBelowCap() {
        // 200 rps × 5 s = 1000; +10% -> 1100.
        int sized = TrueOpenLoopLoadGenerator.autoSizeWorkers(200, 5_000, 0);
        assertEquals(1100, sized);
    }

    @Test
    public void autoSizeFloorsAtMinimum() {
        // 1 rps × 1 s = 1; +10% -> ceil(1.1) = 2; floored at AUTO_SIZE_MIN.
        int sized = TrueOpenLoopLoadGenerator.autoSizeWorkers(1, 1_000, 0);
        assertEquals(TrueOpenLoopLoadGenerator.AUTO_SIZE_MIN, sized);
    }

    @Test
    public void autoSizeReturnsMinForNonPositiveInputs() {
        assertEquals(TrueOpenLoopLoadGenerator.AUTO_SIZE_MIN,
                TrueOpenLoopLoadGenerator.autoSizeWorkers(0, 30_000, 0));
        assertEquals(TrueOpenLoopLoadGenerator.AUTO_SIZE_MIN,
                TrueOpenLoopLoadGenerator.autoSizeWorkers(100, 0, 0));
        assertEquals(TrueOpenLoopLoadGenerator.AUTO_SIZE_MIN,
                TrueOpenLoopLoadGenerator.autoSizeWorkers(-5, 30_000, 0));
    }

    @Test
    public void explicitOverrideBypassesAutoCap() {
        // An explicit operator override can exceed AUTO_SIZE_CAP (e.g. for stress
        // probes deliberately allowing very long tails); auto-sizing's cap is a
        // safety net, not a hard limit on what the user can request.
        int sized = TrueOpenLoopLoadGenerator.autoSizeWorkers(100, 30_000, 5000);
        assertEquals(5000, sized);
    }

    @Test
    public void explicitOverrideStillFlooredAtMinimum() {
        // Override below AUTO_SIZE_MIN is bumped up, to avoid degenerate single-
        // thread pools that defeat the dispatcher.
        int sized = TrueOpenLoopLoadGenerator.autoSizeWorkers(100, 30_000, 1);
        assertEquals(TrueOpenLoopLoadGenerator.AUTO_SIZE_MIN, sized);
    }

    @Test
    public void autoSizeIsMonotonicInRps() {
        int low = TrueOpenLoopLoadGenerator.autoSizeWorkers(10, 30_000, 0);
        int mid = TrueOpenLoopLoadGenerator.autoSizeWorkers(50, 30_000, 0);
        int high = TrueOpenLoopLoadGenerator.autoSizeWorkers(100, 30_000, 0);
        assertTrue("workers should not decrease with higher RPS", low <= mid);
        assertTrue("workers should not decrease with higher RPS", mid <= high);
    }

    @Test
    public void boundedQueueReportsSaturationAndForcedDrainLoss() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Workload blocking = new Workload(null, 42, 1, 1, false, 1) {
            @Override
            public void execute() throws SQLException {
                started.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("interrupted", e);
                }
            }

            @Override
            public String getName() {
                return "blocked";
            }
        };
        TrueOpenLoopLoadGenerator generator = new TrueOpenLoopLoadGenerator(
                blocking, new MetricsCollector(), new MetricsCollector(), 1000, 1, 10);
        try {
            generator.start();
            assertTrue(started.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (generator.getRejectedOps() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(2);
            }
            assertTrue("saturation must be reported", generator.getRejectedOps() > 0);
            assertEquals(1, generator.getQueueCapacity());
            assertEquals(1, generator.getPendingOps());
            generator.stop();
            assertEquals(1, generator.getCancelledQueuedOps());
        } finally {
            release.countDown();
            generator.stop();
        }
    }

    @Test
    public void rejectsInvalidSchedulingAndQueueConfiguration() {
        assertThrows(IllegalArgumentException.class, () -> new TrueOpenLoopLoadGenerator(
                null, new MetricsCollector(), new MetricsCollector(), 0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new TrueOpenLoopLoadGenerator(
                null, new MetricsCollector(), new MetricsCollector(), 1, 1, 0, -2));
    }

    @Test
    public void recordsTimeBetweenSubmissionAndWorkerStart() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch secondStarted = new CountDownLatch(2);
        Workload blocking = new Workload(null, 42, 1, 1, false, 1) {
            @Override
            public void execute() throws SQLException {
                firstStarted.countDown();
                secondStarted.countDown();
                try {
                    release.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("interrupted", e);
                }
            }

            @Override
            public String getName() {
                return "blocked";
            }
        };
        TrueOpenLoopLoadGenerator generator = new TrueOpenLoopLoadGenerator(
                blocking, new MetricsCollector(), new MetricsCollector(), 1000, 1, 1000);
        try {
            generator.start();
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (generator.getPendingOps() == 0 && System.nanoTime() < deadline) {
                Thread.sleep(2);
            }
            assertEquals(1, generator.getPendingOps());
            Thread.sleep(10);
            release.countDown();
            assertTrue(secondStarted.await(2, TimeUnit.SECONDS));
            generator.stop();
            assertTrue(generator.getWorkerQueueDelayNanos() >= TimeUnit.MILLISECONDS.toNanos(10));
            assertTrue(generator.getStartedOps() >= 2);
        } finally {
            release.countDown();
            generator.stop();
        }
    }

    @Test
    public void reportsWorkersStillRunningAfterForcedShutdown() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Workload blocking = new Workload(null, 42, 1, 1, false, 1) {
            @Override
            public void execute() {
                started.countDown();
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
                return "uninterruptible";
            }
        };
        TrueOpenLoopLoadGenerator generator = new TrueOpenLoopLoadGenerator(
                blocking, new MetricsCollector(), new MetricsCollector(), 1000, 1, 10, -1);
        try {
            generator.start();
            assertTrue(started.await(2, TimeUnit.SECONDS));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (generator.getPendingOps() < 2 && System.nanoTime() < deadline) Thread.sleep(2);
            assertTrue(generator.getPendingOps() >= 2);
            assertEquals(0, generator.getRejectedOps());
            generator.stop();
            assertEquals(1, generator.getIncompleteActiveOps());
            assertTrue(generator.getCancelledQueuedOps() >= 2);
        } finally {
            release.countDown();
            generator.stop();
        }
    }

    @Test
    public void changesRateWithoutRestartingWorkerAndRejectsStaleUpdates() throws Exception {
        CountDownLatch first = new CountDownLatch(1);
        CountDownLatch operations = new CountDownLatch(8);
        Set<Long> threads = ConcurrentHashMap.newKeySet();
        Workload workload = new Workload(null, 42, 1, 1, false, 1) {
            @Override
            public void execute() {
                threads.add(Thread.currentThread().getId());
                first.countDown();
                operations.countDown();
            }

            @Override
            public String getName() {
                return "rate-test";
            }
        };
        TrueOpenLoopLoadGenerator generator = new TrueOpenLoopLoadGenerator(
                workload, new MetricsCollector(), new MetricsCollector(), 1, 1, 1000);
        try {
            generator.start();
            assertTrue(first.await(2, TimeUnit.SECONDS));
            assertEquals(1, generator.updateTargetRps(0, 200));
            assertEquals(200, generator.getTargetRps());
            assertTrue("new rate should take effect without waiting for the old interval",
                    operations.await(700, TimeUnit.MILLISECONDS));
            assertEquals(1, threads.size());
            assertThrows(IllegalStateException.class, () -> generator.updateTargetRps(0, 50));
            assertEquals(2, generator.updateTargetRps(1, 50));
            assertEquals(2, generator.getRateVersion());
        } finally {
            generator.stop();
        }
        assertThrows(IllegalStateException.class, () -> generator.updateTargetRps(2, 20));
    }
}
