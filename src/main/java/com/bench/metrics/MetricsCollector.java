package com.bench.metrics;

import org.HdrHistogram.Histogram;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Collects metrics for a benchmark run.
 * Thread-safe for concurrent updates.
 */
public class MetricsCollector {
    private final LatencyRecorder latencyRecorder;
    private final AtomicLong attemptedRequests;
    private final AtomicLong completedRequests;
    private final AtomicLong errors;
    private final AtomicLong failedLatencyNanos;
    private final AtomicLong totalLatencyNanos;
    private final Map<String, AtomicLong> errorsByType;
    /** Captures the first error message seen for each error type, for diagnostics. */
    private final Map<String, String> firstErrorMessageByType;
    private final ReentrantReadWriteLock snapshotLock = new ReentrantReadWriteLock();
    
    private volatile long startTimeMs;
    
    public MetricsCollector() {
        this.latencyRecorder = new LatencyRecorder(600000, 3); // Track up to 600s (10 min) latencies
        this.attemptedRequests = new AtomicLong(0);
        this.completedRequests = new AtomicLong(0);
        this.errors = new AtomicLong(0);
        this.failedLatencyNanos = new AtomicLong(0);
        this.totalLatencyNanos = new AtomicLong(0);
        this.errorsByType = new ConcurrentHashMap<>();
        this.firstErrorMessageByType = new ConcurrentHashMap<>();
        this.startTimeMs = System.currentTimeMillis();
    }
    
    /**
     * Record a request attempt.
     */
    public void recordAttempt() {
        snapshotLock.readLock().lock();
        try {
            attemptedRequests.incrementAndGet();
        } finally {
            snapshotLock.readLock().unlock();
        }
    }
    
    /**
     * Record a completed request with latency.
     * @param latencyNanos Latency in nanoseconds
     */
    public void recordSuccess(long latencyNanos) {
        snapshotLock.readLock().lock();
        try {
            latencyRecorder.recordNanos(latencyNanos);
            completedRequests.incrementAndGet();
            totalLatencyNanos.addAndGet(latencyNanos);
        } finally {
            snapshotLock.readLock().unlock();
        }
    }
    
    /**
     * Record an error.
     * @param errorType Type of error (e.g., "timeout", "sql_exception", "rejected")
     */
    public void recordError(String errorType) {
        recordError(errorType, null);
    }

    /**
     * Record an error with a diagnostic message.
     * The first message seen for each error type is retained for inclusion in the summary.
     * @param errorType Type of error (e.g., "timeout", "sql_exception", "rejected")
     * @param message   Error message from the exception, or null
     */
    public void recordError(String errorType, String message) {
        recordError(errorType, message, -1);
    }

    /**
     * Record an error with a diagnostic message and optional latency.
     * @param errorType Type of error (e.g., "timeout", "sql_exception", "rejected")
     * @param message   Error message from the exception, or null
     * @param latencyNanos Elapsed request latency in nanoseconds, or -1 if unavailable
     */
    public void recordError(String errorType, String message, long latencyNanos) {
        snapshotLock.readLock().lock();
        try {
            errorsByType.computeIfAbsent(errorType, k -> new AtomicLong(0)).incrementAndGet();
            errors.incrementAndGet();
            if (message != null && !message.isBlank()) {
                firstErrorMessageByType.putIfAbsent(errorType, message);
            }
            if (latencyNanos >= 0) {
                failedLatencyNanos.addAndGet(latencyNanos);
                totalLatencyNanos.addAndGet(latencyNanos);
            }
        } finally {
            snapshotLock.readLock().unlock();
        }
    }
    
    /**
     * Get snapshot of current metrics.
     */
    public MetricsSnapshot getSnapshot() {
        return capture(false);
    }

    /**
     * Capture and reset the interval without losing records between those actions.
     */
    public MetricsSnapshot getSnapshotAndReset() {
        return capture(true);
    }

    private MetricsSnapshot capture(boolean reset) {
        MetricsSnapshot snapshot = new MetricsSnapshot();
        Histogram histogram;
        long failedNanos;
        long totalNanos;
        snapshotLock.writeLock().lock();
        try {
            snapshot.setStartTimeMs(startTimeMs);
            snapshot.setTimestampMs(System.currentTimeMillis());
            snapshot.setAttemptedRequests(attemptedRequests.get());
            snapshot.setCompletedRequests(completedRequests.get());
            snapshot.setErrors(errors.get());
            Map<String, Long> errorBreakdown = new HashMap<>();
            errorsByType.forEach((key, value) -> errorBreakdown.put(key, value.get()));
            snapshot.setErrorsByType(errorBreakdown);
            snapshot.setFirstErrorMessageByType(new HashMap<>(firstErrorMessageByType));
            histogram = latencyRecorder.copyHistogram();
            failedNanos = failedLatencyNanos.get();
            totalNanos = totalLatencyNanos.get();
            if (reset) resetLocked(snapshot.getTimestampMs());
        } finally {
            snapshotLock.writeLock().unlock();
        }
        snapshot.setLatencyHistogram(histogram);
        if (histogram.getTotalCount() > 0) {
            snapshot.setP50(histogram.getValueAtPercentile(50.0) / 1000.0);
            snapshot.setP95(histogram.getValueAtPercentile(95.0) / 1000.0);
            snapshot.setP99(histogram.getValueAtPercentile(99.0) / 1000.0);
            snapshot.setP999(histogram.getValueAtPercentile(99.9) / 1000.0);
            snapshot.setMax(histogram.getMaxValue() / 1000.0);
            snapshot.setMean(histogram.getMean() / 1000.0);
        }
        long errorCount = snapshot.getErrors();
        if (errorCount > 0) {
            snapshot.setMeanFailed((failedNanos / 1_000_000.0) / errorCount);
        }
        long totalCount = snapshot.getCompletedRequests() + errorCount;
        if (totalCount > 0) {
            snapshot.setMeanTotal((totalNanos / 1_000_000.0) / totalCount);
        }
        
        return snapshot;
    }
    
    /**
     * Reset all metrics, including the start-time clock.
     * Call this after a warmup period so that elapsed-time calculations
     * (and thus computed RPS values) reflect only the steady-state window.
     */
    public void reset() {
        snapshotLock.writeLock().lock();
        try {
            resetLocked(System.currentTimeMillis());
        } finally {
            snapshotLock.writeLock().unlock();
        }
    }

    private void resetLocked(long startTime) {
        attemptedRequests.set(0);
        completedRequests.set(0);
        errors.set(0);
        failedLatencyNanos.set(0);
        totalLatencyNanos.set(0);
        errorsByType.clear();
        firstErrorMessageByType.clear();
        latencyRecorder.reset();
        startTimeMs = startTime;
    }
    
    /**
     * Get the latency recorder for advanced operations. Mutating it directly bypasses
     * the collector's snapshot and reset synchronization.
     */
    public LatencyRecorder getLatencyRecorder() {
        return latencyRecorder;
    }
    
    public long getStartTimeMs() {
        return startTimeMs;
    }
}
