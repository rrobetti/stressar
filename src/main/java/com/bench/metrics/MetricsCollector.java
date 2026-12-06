package com.bench.metrics;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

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
        attemptedRequests.incrementAndGet();
    }
    
    /**
     * Record a completed request with latency.
     * @param latencyNanos Latency in nanoseconds
     */
    public void recordSuccess(long latencyNanos) {
        completedRequests.incrementAndGet();
        latencyRecorder.recordNanos(latencyNanos);
        totalLatencyNanos.addAndGet(latencyNanos);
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
        errors.incrementAndGet();
        errorsByType.computeIfAbsent(errorType, k -> new AtomicLong(0)).incrementAndGet();
        if (message != null && !message.isBlank()) {
            firstErrorMessageByType.putIfAbsent(errorType, message);
        }
        if (latencyNanos >= 0) {
            failedLatencyNanos.addAndGet(latencyNanos);
            totalLatencyNanos.addAndGet(latencyNanos);
        }
    }
    
    /**
     * Get snapshot of current metrics.
     */
    public MetricsSnapshot getSnapshot() {
        MetricsSnapshot snapshot = new MetricsSnapshot();
        snapshot.setStartTimeMs(startTimeMs);
        snapshot.setTimestampMs(System.currentTimeMillis());
        snapshot.setAttemptedRequests(attemptedRequests.get());
        snapshot.setCompletedRequests(completedRequests.get());
        snapshot.setErrors(errors.get());
        
        // Copy error breakdown
        Map<String, Long> errorBreakdown = new HashMap<>();
        errorsByType.forEach((key, value) -> errorBreakdown.put(key, value.get()));
        snapshot.setErrorsByType(errorBreakdown);

        // First error messages per type
        snapshot.setFirstErrorMessageByType(new HashMap<>(firstErrorMessageByType));
        
        // Latency percentiles
        long count = latencyRecorder.getCount();
        if (count > 0) {
            snapshot.setP50(latencyRecorder.getPercentile(50.0));
            snapshot.setP95(latencyRecorder.getPercentile(95.0));
            snapshot.setP99(latencyRecorder.getPercentile(99.0));
            snapshot.setP999(latencyRecorder.getPercentile(99.9));
            snapshot.setMax(latencyRecorder.getMax());
            snapshot.setMean(latencyRecorder.getMean());
        }
        long errorCount = errors.get();
        if (errorCount > 0) {
            snapshot.setMeanFailed((failedLatencyNanos.get() / 1_000_000.0) / errorCount);
        }
        long totalCount = completedRequests.get() + errorCount;
        if (totalCount > 0) {
            snapshot.setMeanTotal((totalLatencyNanos.get() / 1_000_000.0) / totalCount);
        }
        
        return snapshot;
    }
    
    /**
     * Reset all metrics, including the start-time clock.
     * Call this after a warmup period so that elapsed-time calculations
     * (and thus computed RPS values) reflect only the steady-state window.
     */
    public void reset() {
        attemptedRequests.set(0);
        completedRequests.set(0);
        errors.set(0);
        failedLatencyNanos.set(0);
        totalLatencyNanos.set(0);
        errorsByType.clear();
        firstErrorMessageByType.clear();
        latencyRecorder.reset();
        startTimeMs = System.currentTimeMillis();
    }
    
    /**
     * Get the latency recorder for advanced operations.
     */
    public LatencyRecorder getLatencyRecorder() {
        return latencyRecorder;
    }
    
    public long getStartTimeMs() {
        return startTimeMs;
    }
}
