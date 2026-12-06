package com.bench.load;

import com.bench.metrics.MetricsCollector;
import com.bench.workloads.Workload;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * True open-loop load generator using absolute time-based scheduling.
 * <p>
 * Unlike scheduleAtFixedRate which queues tasks and causes catch-up bursts,
 * this implementation maintains absolute timestamps for each operation and
 * tracks when the system falls behind schedule.
 * <p>
 * Key characteristics:
 * - Single dispatcher thread schedules operations based on absolute time
 * - nextSendTimeNanos += intervalNanos for each operation
 * - If late (now > nextSendTime), records scheduling delay and proceeds immediately
 * - Worker pool executes operations asynchronously
 * - Tracks attempted vs achieved RPS and missed opportunities
 */
public class TrueOpenLoopLoadGenerator extends LoadGenerator {
    /**
     * Hard upper bound on auto-sized worker threads, to protect the bench JVM from
     * pathological sizing (e.g. high RPS × long timeout) without silently capping
     * an explicit override.
     */
    static final int AUTO_SIZE_CAP = 2000;

    /**
     * Lower bound on auto-sized worker threads.
     */
    static final int AUTO_SIZE_MIN = 4;

    /**
     * Multiplicative headroom applied to the Little's-Law floor, so that brief
     * latency spikes do not immediately backlog the dispatcher.
     */
    static final double AUTO_SIZE_HEADROOM = 1.10;

    private final AtomicReference<Rate> rate;
    private final int numWorkers;
    private final long shutdownAwaitMs;
    private final int queueCapacity;
    private ThreadPoolExecutor workers;
    private Thread dispatcherThread;
    
    // Metrics for open-loop correctness
    private final AtomicLong cancelledQueuedOps = new AtomicLong(0);
    private final AtomicLong incompleteActiveOps = new AtomicLong(0);
    
    /**
     * Create a true open-loop load generator with an explicit worker-pool size and
     * shutdown drain budget. Callers (see {@link #autoSizeWorkers(int, int, int)})
     * are expected to derive {@code numWorkers} from Little's Law over the
     * connection-acquisition timeout, so that the load generator can absorb the
     * worst latency the SUT is permitted to produce without silently queuing.
     *
     * @param workload The workload to execute
     * @param metrics Cumulative metrics collector
     * @param intervalMetrics Interval metrics collector
     * @param targetRps Target requests per second
     * @param numWorkers Worker pool size (must be &ge; 1)
     * @param shutdownAwaitMs Time to wait for in-flight ops to drain on stop, in ms
     */
    public TrueOpenLoopLoadGenerator(Workload workload, MetricsCollector metrics,
                                     MetricsCollector intervalMetrics, int targetRps,
                                     int numWorkers, long shutdownAwaitMs) {
        this(workload, metrics, intervalMetrics, targetRps, numWorkers, shutdownAwaitMs, 0);
    }

    /**
     * Queue capacity 0 uses the worker count; -1 selects the legacy unbounded queue.
     */
    public TrueOpenLoopLoadGenerator(Workload workload, MetricsCollector metrics,
                                     MetricsCollector intervalMetrics, int targetRps,
                                     int numWorkers, long shutdownAwaitMs, int queueCapacity) {
        super(workload, metrics, intervalMetrics);
        if (numWorkers < 1) {
            throw new IllegalArgumentException("numWorkers must be >= 1, got " + numWorkers);
        }
        if (targetRps < 1 || targetRps > 1_000_000_000) {
            throw new IllegalArgumentException("targetRps must be between 1 and 1000000000");
        }
        if (shutdownAwaitMs < 0) {
            throw new IllegalArgumentException("shutdownAwaitMs must be >= 0, got " + shutdownAwaitMs);
        }
        if (queueCapacity < -1) {
            throw new IllegalArgumentException("queueCapacity must be -1, 0, or a positive integer");
        }
        this.rate = new AtomicReference<>(new Rate(0, targetRps));
        this.numWorkers = numWorkers;
        this.shutdownAwaitMs = shutdownAwaitMs;
        this.queueCapacity = queueCapacity == 0 ? numWorkers : queueCapacity;
    }

    /**
     * Backward-compatible constructor that auto-sizes the worker pool from
     * {@code targetRps} alone, assuming the default 30 s connection-acquisition
     * timeout and a 35 s shutdown drain budget.
     */
    public TrueOpenLoopLoadGenerator(Workload workload, MetricsCollector metrics,
                                     MetricsCollector intervalMetrics, int targetRps) {
        this(workload, metrics, intervalMetrics, targetRps,
                autoSizeWorkers(targetRps, 30_000, 0),
                30_000L + 5_000L);
    }

    /**
     * Compute the worker-pool size from Little's Law: at steady state, the
     * maximum number of in-flight requests the SUT is allowed to hold is
     * {@code targetRps × (connectionTimeoutMs/1000)}, because the connection
     * acquisition timeout is the contract for "no request may take longer than
     * this before failing". A small multiplicative headroom is applied to
     * tolerate brief latency spikes without immediately backlogging the
     * dispatcher, and the result is clamped to a sane range to protect the
     * bench JVM. An explicit {@code overrideMaxConcurrency} (&gt; 0) bypasses
     * the formula and the upper clamp (it is still floored at {@link #AUTO_SIZE_MIN}).
     *
     * @param targetRps Target requests per second
     * @param connectionTimeoutMs Connection-acquisition timeout in milliseconds
     *                            (the per-request latency ceiling)
     * @param overrideMaxConcurrency Optional explicit override; &le; 0 means auto
     * @return Number of worker threads to allocate
     */
    public static int autoSizeWorkers(int targetRps, int connectionTimeoutMs,
                                       int overrideMaxConcurrency) {
        if (overrideMaxConcurrency > 0) {
            return Math.max(AUTO_SIZE_MIN, overrideMaxConcurrency);
        }
        if (targetRps <= 0 || connectionTimeoutMs <= 0) {
            return AUTO_SIZE_MIN;
        }
        // Little's Law: in-flight = arrival_rate × max_residence_time
        double floor = (double) targetRps * (connectionTimeoutMs / 1000.0);
        long sized = (long) Math.ceil(floor * AUTO_SIZE_HEADROOM);
        if (sized < AUTO_SIZE_MIN) {
            return AUTO_SIZE_MIN;
        }
        if (sized > AUTO_SIZE_CAP) {
            return AUTO_SIZE_CAP;
        }
        return (int) sized;
    }
    
    @Override
    public void start() {
        if (running.getAndSet(true)) {
            logger.warn("Load generator already running");
            return;
        }
        
        stopping.set(false);
        BlockingQueue<Runnable> queue = queueCapacity == -1
                ? new LinkedBlockingQueue<>() : new ArrayBlockingQueue<>(queueCapacity);
        workers = new ThreadPoolExecutor(numWorkers, numWorkers, 0L, TimeUnit.MILLISECONDS,
                queue, new ThreadPoolExecutor.AbortPolicy());
        if (queueCapacity == -1) {
            logger.warn("Legacy unbounded open-loop queue enabled; saturation may exhaust memory");
        }
        
        logger.info("Starting true open-loop load generator: target={} rps, workers={}, queue capacity={}",
                   rate.get().targetRps, numWorkers, queueCapacity == -1 ? "unbounded" : queueCapacity);
        
        // Start dispatcher thread
        dispatcherThread = new Thread(this::dispatchLoop, "open-loop-dispatcher");
        dispatcherThread.setDaemon(false);
        dispatcherThread.start();
    }
    
    /**
     * Main dispatch loop - maintains absolute time schedule.
     */
    private void dispatchLoop() {
        Rate currentRate = rate.get();
        long intervalNanos = 1_000_000_000L / currentRate.targetRps;
        long nextSendTimeNanos = System.nanoTime();
        
        logger.info("Dispatcher starting: intervalNanos={}", intervalNanos);
        
        while (!stopping.get()) {
            long nowNanos = System.nanoTime();
            Rate updatedRate = rate.get();
            if (updatedRate.version != currentRate.version) {
                currentRate = updatedRate;
                intervalNanos = 1_000_000_000L / currentRate.targetRps;
                nextSendTimeNanos = nowNanos + intervalNanos;
            }

            if (nowNanos < nextSendTimeNanos) {
                long waitNanos = nextSendTimeNanos - nowNanos;
                if (waitNanos > 10_000) {
                    LockSupport.parkNanos(waitNanos - 10_000);
                } else {
                    while (System.nanoTime() < nextSendTimeNanos && !stopping.get()
                            && rate.get() == currentRate) {
                        Thread.onSpinWait();
                    }
                }
                continue;
            }

            MetricsEpoch phase = currentMetrics();
            DispatchMetrics diagnostics = phase.dispatch;
            if (nowNanos > nextSendTimeNanos) {
                long delayNanos = nowNanos - nextSendTimeNanos;
                diagnostics.schedulingDelaysNanos.addAndGet(delayNanos);
                
                // If we're more than one interval late, we've missed opportunities
                long missedIntervals = delayNanos / intervalNanos;
                if (missedIntervals > 0) {
                    diagnostics.missedOpportunities.addAndGet(missedIntervals);
                    logger.debug("Missed {} operation opportunities (system overloaded)", missedIntervals);
                }
                
                if (missedIntervals > 0) {
                    nextSendTimeNanos = nowNanos + intervalNanos;
                } else {
                    nextSendTimeNanos += intervalNanos;
                }
            } else {
                nextSendTimeNanos += intervalNanos;
            }

            submitOperationToPool(phase);
        }
        
        logger.info("Dispatcher stopped. Total attempted ops: {}, missed opportunities: {}, rejected ops: {}, " +
                   "total scheduling delay: {} ms",
                   getAttemptedOps(), getMissedOpportunities(), getRejectedOps(),
                   getSchedulingDelaysNanos() / 1_000_000);
    }

    private void submitOperationToPool(MetricsEpoch phase) {
        // Submit operation to worker pool (if not stopping)
        if (!stopping.get()) {
            DispatchMetrics diagnostics = phase.dispatch;
            diagnostics.attemptedOps.incrementAndGet();
            long enqueuedAt = System.nanoTime();
            try {
                workers.execute(() -> {
                    diagnostics.workerQueueDelayNanos.addAndGet(System.nanoTime() - enqueuedAt);
                    diagnostics.startedOps.incrementAndGet();
                    executeScheduledWorkload(phase);
                });
            } catch (RejectedExecutionException e) {
                long count = diagnostics.rejectedOps.incrementAndGet();
                if (count == 1) {
                    logger.warn("Open-loop worker queue is full; rejected operations will be reported in the summary");
                }
            }
        }
    }

    @Override
    public void stop() throws InterruptedException {
        if (!running.get()) {
            return;
        }
        
        logger.info("Stopping true open-loop load generator");
        stopping.set(true);
        
        // Stop dispatcher thread
        if (dispatcherThread != null) {
            dispatcherThread.interrupt();
            dispatcherThread.join(5000);
        }
        
        // Shutdown worker pool
        if (workers != null) {
            workers.shutdown();
            if (!workers.awaitTermination(shutdownAwaitMs, TimeUnit.MILLISECONDS)) {
                logger.warn("Worker pool did not drain within {} ms; forcing shutdown", shutdownAwaitMs);
                int cancelled = workers.shutdownNow().size();
                cancelledQueuedOps.addAndGet(cancelled);
                if (cancelled > 0) {
                    logger.warn("Cancelled {} queued operations during forced shutdown", cancelled);
                }
                if (!workers.awaitTermination(1, TimeUnit.SECONDS)) {
                    int incomplete = workers.getActiveCount();
                    incompleteActiveOps.set(incomplete);
                    logger.warn("{} operations remained active after forced shutdown; results are incomplete", incomplete);
                }
            }
        }
        
        running.set(false);
        logger.info("True open-loop load generator stopped");
    }
    
    /**
     * Reset current diagnostic counters for legacy callers. Queued and in-flight
     * operations can still update them after the reset.
     */
    public void resetAtWarmupEnd() {
        DispatchMetrics diagnostics = currentMetrics().dispatch;
        diagnostics.attemptedOps.set(0);
        diagnostics.missedOpportunities.set(0);
        diagnostics.schedulingDelaysNanos.set(0);
        diagnostics.rejectedOps.set(0);
        cancelledQueuedOps.set(0);
        diagnostics.workerQueueDelayNanos.set(0);
        diagnostics.startedOps.set(0);
        incompleteActiveOps.set(0);
    }

    /**
     * Get total attempted operations.
     */
    public long getAttemptedOps() {
        return currentMetrics().dispatch.attemptedOps.get();
    }
    
    /**
     * Get total missed opportunities (when system fell behind).
     */
    public long getMissedOpportunities() {
        return currentMetrics().dispatch.missedOpportunities.get();
    }

    public long getRejectedOps() {
        return currentMetrics().dispatch.rejectedOps.get();
    }

    public long getCancelledQueuedOps() {
        return cancelledQueuedOps.get();
    }

    public int getPendingOps() {
        return workers == null ? 0 : workers.getQueue().size();
    }

    public int getQueueCapacity() {
        return queueCapacity;
    }

    /**
     * Atomically replace the rate if the caller's version is current.
     * An update does not restart workers or clear queued operations.
     */
    public long updateTargetRps(long expectedVersion, int targetRps) {
        if (targetRps < 1 || targetRps > 1_000_000_000) {
            throw new IllegalArgumentException("targetRps must be between 1 and 1000000000");
        }
        if (!running.get() || stopping.get()) {
            throw new IllegalStateException("Load generator is not running");
        }
        Rate previous = rate.get();
        if (previous.version != expectedVersion) {
            throw new IllegalStateException("Stale rate version");
        }
        Rate next = new Rate(Math.addExact(previous.version, 1), targetRps);
        if (!rate.compareAndSet(previous, next)) {
            throw new IllegalStateException("Stale rate version");
        }
        LockSupport.unpark(dispatcherThread);
        return next.version;
    }

    public long getRateVersion() {
        return rate.get().version;
    }

    public int getTargetRps() {
        return rate.get().targetRps;
    }

    private static final class Rate {
        private final long version;
        private final int targetRps;

        private Rate(long version, int targetRps) {
            this.version = version;
            this.targetRps = targetRps;
        }
    }

    public long getWorkerQueueDelayNanos() {
        return currentMetrics().dispatch.workerQueueDelayNanos.get();
    }

    public long getStartedOps() {
        return currentMetrics().dispatch.startedOps.get();
    }

    public long getIncompleteActiveOps() {
        return incompleteActiveOps.get();
    }
    
    /**
     * Get total scheduling delay in nanoseconds.
     */
    public long getSchedulingDelaysNanos() {
        return currentMetrics().dispatch.schedulingDelaysNanos.get();
    }
}
