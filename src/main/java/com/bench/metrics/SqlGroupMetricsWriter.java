package com.bench.metrics;

import com.bench.plan.SqlWorkloadMixConfig;
import com.google.gson.GsonBuilder;

import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class SqlGroupMetricsWriter {
    private SqlGroupMetricsWriter() {}

    public static void write(Path output, SqlWorkloadMixConfig mix, Map<String, MetricsSnapshot> snapshots,
                             long startMs, long endMs) throws Exception {
        Report report = new Report();
        report.measurementStartMs = startMs;
        report.measurementEndMs = endMs;
        int index = 0;
        for (SqlWorkloadMixConfig.Group group : mix.getGroups()) {
            GroupResult result = new GroupResult();
            result.name = group.getName();
            result.weight = group.getWeight();
            MetricsSnapshot snapshot = snapshots.get(group.getName());
            if (snapshot != null) {
                result.attempted = snapshot.getAttemptedRequests();
                result.successful = snapshot.getCompletedRequests();
                result.failed = snapshot.getErrors();
                result.errorsByType = snapshot.getErrorsByType();
                if (result.successful > 0) {
                    result.p50Ms = snapshot.getP50();
                    result.p95Ms = snapshot.getP95();
                    result.p99Ms = snapshot.getP99();
                    result.p999Ms = snapshot.getP999();
                    result.maxMs = snapshot.getMax();
                    result.meanSuccessfulMs = snapshot.getMean();
                    result.histogramFile = String.format(Locale.ROOT, "sql-group-%03d.hdr", index);
                    LatencyRecorder.exportHistogramToLog(snapshot.copyLatencyHistogram(),
                            output.resolve(result.histogramFile).toString(), startMs);
                }
            }
            result.incomplete = result.attempted - result.successful - result.failed;
            if (endMs > startMs) {
                double seconds = (endMs - startMs) / 1000.0;
                result.attemptedRps = result.attempted / seconds;
                result.successfulRps = result.successful / seconds;
                result.failedRps = result.failed / seconds;
            }
            report.groups.add(result);
            index++;
        }
        try (Writer writer = Files.newBufferedWriter(output.resolve("sql-groups.json"), StandardCharsets.UTF_8)) {
            new GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(report, writer);
        }
    }

    private static final class Report {
        final int schemaVersion = 1;
        long measurementStartMs;
        long measurementEndMs;
        final List<GroupResult> groups = new ArrayList<>();
    }

    private static final class GroupResult {
        String name;
        long weight;
        long attempted;
        long successful;
        long failed;
        long incomplete;
        Double attemptedRps;
        Double successfulRps;
        Double failedRps;
        Map<String, Long> errorsByType = Collections.emptyMap();
        Double p50Ms;
        Double p95Ms;
        Double p99Ms;
        Double p999Ms;
        Double maxMs;
        Double meanSuccessfulMs;
        String histogramFile;
    }
}
