package com.bench.config;

import com.bench.plan.SqlWorkloadConfig;
import com.bench.plan.SqlWorkloadMixConfig;

/**
 * Workload configuration.
 */
public class WorkloadConfig {
    private WorkloadType type;
    private int targetRps;  // For open-loop mode
    private int concurrency; // For closed-loop mode
    private boolean openLoop = true;
    private int warmupSeconds = 300;
    private int durationSeconds = 600;
    private int cooldownSeconds = 120;
    private int repeatCount = 5;
    private long seed = 42L;

    // Open-loop worker-pool sizing override. 0 or negative => auto-size from
    // targetRps × connectionTimeoutMs (Little's Law) in BenchmarkRunner.
    private int openLoopMaxConcurrency = 0;
    private int openLoopQueueCapacity = 0;
    
    // Workload-specific parameters
    private double queryAPercent = 0.30;  // For W1
    private double writePercent = 0.20;   // For mixed workloads
    private double slowQueryPercent = 0.01; // For W3
    private double olapPercent = 0.10;    // For W5_HTAP: fraction of ops routed to OLAP
    
    // Parameter distributions
    private boolean useZipf = false;
    private double zipfAlpha = 1.1;
    private SqlWorkloadConfig sql;
    private SqlWorkloadMixConfig sqlGroups;
    
    public enum WorkloadType {
        W1_READ_ONLY,
        W2_READ_WRITE,
        W2_MIXED,
        W2_WRITE_ONLY,
        W3_SLOW_QUERY,
        W4_OLAP,
        W5_HTAP,
        CUSTOM_SQL,
        CUSTOM_SQL_MIX
    }

    public SqlWorkloadConfig getSql() { return sql; }

    public void setSql(SqlWorkloadConfig sql) { this.sql = sql; }
    public SqlWorkloadMixConfig getSqlGroups() { return sqlGroups; }
    public void setSqlGroups(SqlWorkloadMixConfig sqlGroups) { this.sqlGroups = sqlGroups; }

    public WorkloadType getType() {
        return type;
    }

    public void setType(WorkloadType type) {
        this.type = type;
    }

    public int getTargetRps() {
        return targetRps;
    }

    public void setTargetRps(int targetRps) {
        this.targetRps = targetRps;
    }

    public int getConcurrency() {
        return concurrency;
    }

    public void setConcurrency(int concurrency) {
        this.concurrency = concurrency;
    }

    public boolean isOpenLoop() {
        return openLoop;
    }

    public void setOpenLoop(boolean openLoop) {
        this.openLoop = openLoop;
    }

    public int getWarmupSeconds() {
        return warmupSeconds;
    }

    public void setWarmupSeconds(int warmupSeconds) {
        this.warmupSeconds = warmupSeconds;
    }

    public int getDurationSeconds() {
        return durationSeconds;
    }

    public void setDurationSeconds(int durationSeconds) {
        this.durationSeconds = durationSeconds;
    }

    public int getCooldownSeconds() {
        return cooldownSeconds;
    }

    public void setCooldownSeconds(int cooldownSeconds) {
        this.cooldownSeconds = cooldownSeconds;
    }

    public int getRepeatCount() {
        return repeatCount;
    }

    public void setRepeatCount(int repeatCount) {
        this.repeatCount = repeatCount;
    }

    public long getSeed() {
        return seed;
    }

    public void setSeed(long seed) {
        this.seed = seed;
    }

    public double getQueryAPercent() {
        return queryAPercent;
    }

    public void setQueryAPercent(double queryAPercent) {
        this.queryAPercent = queryAPercent;
    }

    public double getWritePercent() {
        return writePercent;
    }

    public void setWritePercent(double writePercent) {
        this.writePercent = writePercent;
    }

    public double getSlowQueryPercent() {
        return slowQueryPercent;
    }

    public void setSlowQueryPercent(double slowQueryPercent) {
        this.slowQueryPercent = slowQueryPercent;
    }

    public double getOlapPercent() {
        return olapPercent;
    }

    public void setOlapPercent(double olapPercent) {
        this.olapPercent = olapPercent;
    }

    public boolean isUseZipf() {
        return useZipf;
    }

    public void setUseZipf(boolean useZipf) {
        this.useZipf = useZipf;
    }

    public double getZipfAlpha() {
        return zipfAlpha;
    }

    public void setZipfAlpha(double zipfAlpha) {
        this.zipfAlpha = zipfAlpha;
    }

    public int getOpenLoopMaxConcurrency() {
        return openLoopMaxConcurrency;
    }

    public int getOpenLoopQueueCapacity() {
        return openLoopQueueCapacity;
    }

    public void setOpenLoopQueueCapacity(int openLoopQueueCapacity) {
        this.openLoopQueueCapacity = openLoopQueueCapacity;
    }

    public void setOpenLoopMaxConcurrency(int openLoopMaxConcurrency) {
        this.openLoopMaxConcurrency = openLoopMaxConcurrency;
    }
}
