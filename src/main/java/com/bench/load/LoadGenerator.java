package com.bench.load;

import com.bench.metrics.MetricsCollector;
import com.bench.workloads.GroupedWorkload;
import com.bench.workloads.Workload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Abstract base for load generators.
 */
public abstract class LoadGenerator {
    protected static final Logger logger = LoggerFactory.getLogger(LoadGenerator.class);

    /** Number of initial errors per exception type to log at WARN before switching to DEBUG. */
    private static final long WARN_ERROR_LIMIT = 3;

    protected final Workload workload;
    /** Original collectors; direct writes bypass phase attribution. */
    @Deprecated protected final MetricsCollector metrics;
    @Deprecated protected final MetricsCollector intervalMetrics;
    private final AtomicReference<MetricsEpoch> epoch;
    private final ThreadLocal<MetricsEpoch> scheduledEpoch = new ThreadLocal<>();
    protected final AtomicBoolean running = new AtomicBoolean(false);
    protected final AtomicBoolean stopping = new AtomicBoolean(false);

    // Counter used to suppress repetitive WARN logging after the first few errors
    private final ConcurrentHashMap<String, AtomicLong> errorWarnCounts = new ConcurrentHashMap<>();
    
    public LoadGenerator(Workload workload, MetricsCollector metrics, MetricsCollector intervalMetrics) {
        this.workload = workload;
        this.metrics = metrics;
        this.intervalMetrics = intervalMetrics;
        this.epoch = new AtomicReference<>(new MetricsEpoch(metrics, intervalMetrics));
    }

    static final class MetricsEpoch {
        final MetricsCollector cumulative;
        final MetricsCollector interval;
        final DispatchMetrics dispatch = new DispatchMetrics();
        final ConcurrentHashMap<String, MetricsCollector> groups = new ConcurrentHashMap<>();

        MetricsEpoch(MetricsCollector cumulative, MetricsCollector interval) {
            this.cumulative = cumulative;
            this.interval = interval;
        }
    }

    static final class DispatchMetrics {
        final AtomicLong schedulingDelaysNanos = new AtomicLong();
        final AtomicLong missedOpportunities = new AtomicLong();
        final AtomicLong attemptedOps = new AtomicLong();
        final AtomicLong rejectedOps = new AtomicLong();
        final AtomicLong workerQueueDelayNanos = new AtomicLong();
        final AtomicLong startedOps = new AtomicLong();
    }

    final MetricsEpoch currentMetrics() {
        return epoch.get();
    }

    final void beginMeasurement() {
        epoch.set(new MetricsEpoch(new MetricsCollector(), new MetricsCollector()));
    }
    
    /**
     * Start the load generator.
     */
    public abstract void start();
    
    /**
     * Stop the load generator gracefully.
     */
    public abstract void stop() throws InterruptedException;
    
    /**
     * Execute a single workload iteration and record metrics.
     * Records into both cumulative and interval metrics collectors.
     */
    protected void executeWorkload() {
        MetricsEpoch scheduled = scheduledEpoch.get();
        executeWorkload(scheduled == null ? currentMetrics() : scheduled);
    }

    final void executeScheduledWorkload(MetricsEpoch phase) {
        scheduledEpoch.set(phase);
        try {
            executeWorkload();
        } finally {
            scheduledEpoch.remove();
        }
    }

    private void executeWorkload(MetricsEpoch phase) {
        MetricsCollector metrics = phase.cumulative;
        MetricsCollector intervalMetrics = phase.interval;
        metrics.recordAttempt();
        intervalMetrics.recordAttempt();
        long startNanos = System.nanoTime();
        MetricsCollector[] group = workload instanceof GroupedWorkload ? new MetricsCollector[1] : null;
        
        try {
            if (group != null) {
                ((GroupedWorkload) workload).execute(name -> {
                    if (name == null || group[0] != null) throw new IllegalStateException("Invalid workload group selection");
                    group[0] = phase.groups.computeIfAbsent(name, ignored -> new MetricsCollector());
                    group[0].recordAttempt();
                });
            } else {
                workload.execute();
            }
            long latencyNanos = System.nanoTime() - startNanos;
            metrics.recordSuccess(latencyNanos);
            intervalMetrics.recordSuccess(latencyNanos);
            if (group != null && group[0] != null) group[0].recordSuccess(latencyNanos);
            
        } catch (Exception e) {
            long latencyNanos = System.nanoTime() - startNanos;
            String errorType = e.getClass().getSimpleName();
            // Anonymous/local classes can have empty simple names; fall back to FQCN.
            if (errorType.isEmpty()) {
                errorType = e.getClass().getName();
            }
            String errorMessage = (e.getMessage() != null) ? e.getMessage() : "";

            metrics.recordError(errorType, errorMessage, latencyNanos);
            intervalMetrics.recordError(errorType, errorMessage, latencyNanos);
            if (group != null && group[0] != null) group[0].recordError(errorType, null, latencyNanos);

            long n = errorWarnCounts.computeIfAbsent(errorType, ignored -> new AtomicLong(0))
                .incrementAndGet();
            if (n <= WARN_ERROR_LIMIT) {
                logger.warn("Workload exception type={} (occurrence {}): {}", errorType, n, errorMessage);
                logger.debug("Workload exception stack trace type={} (occurrence {})", errorType, n, e);
            } else {
                logger.debug("Workload exception type={}: {}", errorType, errorMessage);
            }
        }
    }
    
    public boolean isRunning() {
        return running.get();
    }
}
