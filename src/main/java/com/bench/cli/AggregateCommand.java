package com.bench.cli;

import com.bench.metrics.SummaryWriter;
import com.bench.report.HistogramAggregator;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.HdrHistogram.Histogram;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.Callable;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Aggregates benchmark results across multiple runs and instances.
 */
@Command(
    name = "aggregate",
    description = "Aggregate benchmark results from multiple runs and instances"
)
public class AggregateCommand implements Callable<Integer> {
    private static final Logger logger = LoggerFactory.getLogger(AggregateCommand.class);
    
    @Option(names = {"-i", "--input-dir"}, description = "Input directory with raw results", defaultValue = "results/raw")
    private String inputDir;
    
    @Option(names = {"-o", "--output-file"}, description = "Output CSV file", defaultValue = "results/summary_aggregated.csv")
    private String outputFile;

    @Option(names = "--replica-dir", description = "Aggregate one Ansible run containing replica-N directories")
    private Path replicaDir;
    
    private final Gson gson = new GsonBuilder().setPrettyPrinting().create();
    
    @Override
    public Integer call() throws Exception {
        if (replicaDir != null) {
            return aggregateReplicaDirectory();
        }
        logger.info("Aggregating results from: {}", inputDir);
        
        Path inputPath = Paths.get(inputDir);
        if (!Files.exists(inputPath) || !Files.isDirectory(inputPath)) {
            logger.error("Input directory does not exist or is not a directory: {}", inputDir);
            return 1;
        }
        
        // Scan directory structure and group runs
        Map<String, List<RunData>> groupedRuns = scanAndGroupRuns(inputPath);
        
        if (groupedRuns.isEmpty()) {
            logger.error("No benchmark runs found in: {}", inputDir);
            return 1;
        }
        
        logger.info("Found {} unique configurations with multiple runs", groupedRuns.size());
        
        // Aggregate each group
        List<AggregatedResult> results = new ArrayList<>();
        for (Map.Entry<String, List<RunData>> entry : groupedRuns.entrySet()) {
            String key = entry.getKey();
            List<RunData> runs = entry.getValue();
            
            logger.info("Aggregating {} runs for: {}", runs.size(), key);
            AggregatedResult aggregated = aggregateRuns(key, runs);
            if (aggregated != null) {
                results.add(aggregated);
            }
        }
        
        // Write summary CSV
        writeSummaryCsv(results);
        
        logger.info("Aggregation complete. Results written to: {}", outputFile);
        return 0;
    }

    private int aggregateReplicaDirectory() throws Exception {
        if (!Files.isDirectory(replicaDir)) {
            throw new IOException("Replica directory does not exist: " + replicaDir);
        }
        List<Path> paths;
        try (Stream<Path> entries = Files.list(replicaDir)) {
            paths = entries.filter(Files::isDirectory)
                    .filter(p -> p.getFileName().toString().startsWith("replica-"))
                    .sorted().collect(Collectors.toList());
        }
        if (paths.isEmpty()) throw new IOException("No replica directories in " + replicaDir);
        List<RunData> runs = new ArrayList<>();
        SummaryWriter.BenchmarkRunInfo firstInfo = null;
        for (Path path : paths) {
            String id = path.getFileName().toString().substring("replica-".length());
            if (!id.matches("0|[1-9][0-9]*")) throw new IOException("Invalid replica directory: " + path);
            RunData run = readSummary(path.resolve("summary.json"));
            SummaryWriter.BenchmarkRunInfo info = run.summary.runInfo;
            if (info == null || info.sut == null || info.workload == null || info.loadMode == null) {
                throw new IOException("Missing run configuration in " + run.summaryPath);
            }
            if (firstInfo == null) {
                firstInfo = info;
            } else if (!Objects.equals(firstInfo.sut, info.sut)
                    || !Objects.equals(firstInfo.workload, info.workload)
                    || !Objects.equals(firstInfo.loadMode, info.loadMode)
                    || firstInfo.targetRps != info.targetRps || firstInfo.concurrency != info.concurrency
                    || firstInfo.durationSeconds != info.durationSeconds) {
                throw new IOException("Replica run configurations differ: " + run.summaryPath);
            }
            run.instanceId = Integer.parseInt(id);
            run.runNumber = 0;
            run.hdrPath = path.resolve("hdr.hlog");
            runs.add(run);
        }
        AggregatedResult result = aggregateRuns("report/report/report/rps_1", runs);
        if (runs.size() == 1) aggregateInstances(result, runs);
        writeSummaryCsv(Collections.singletonList(result));
        return 0;
    }
    
    private Map<String, List<RunData>> scanAndGroupRuns(Path rootPath) throws Exception {
        Map<String, List<RunData>> grouped = new HashMap<>();
        
        try (Stream<Path> paths = Files.walk(rootPath)) {
            for (Path summaryPath : paths.filter(p -> p.getFileName().toString().equals("summary.json"))
                    .collect(Collectors.toList())) {
                try {
                    RunData runData = parseRunMetadata(rootPath, summaryPath);
                    grouped.computeIfAbsent(generateGroupKey(runData), k -> new ArrayList<>()).add(runData);
                } catch (Exception e) {
                    throw new IOException("Failed to process summary: " + summaryPath, e);
                }
            }
        }
        
        return grouped;
    }
    
    private RunData parseRunMetadata(Path rootPath, Path summaryPath) throws Exception {
        RunData data = readSummary(summaryPath);

        // Extract from path structure: results/raw/{timestamp}/{sut}/{workload}/{level}/{run_or_instance}/...
        Path relativePath = rootPath.relativize(summaryPath.getParent());
        String[] parts = relativePath.toString().split(java.util.regex.Pattern.quote(File.separator));

        if (parts.length < 4) {
            throw new IOException("Unexpected path structure: " + relativePath);
        }

        int idx = 0;
        data.timestamp = parts[idx++];
        data.sut = parts[idx++];
        data.workload = parts[idx++];

        // Parse RPS/level directory
        String levelDir = parts[idx++];
        if (levelDir.startsWith("rps_")) {
            data.rps = Integer.parseInt(levelDir.substring(4));
        } else if (levelDir.startsWith("overload_")) {
            data.rps = Integer.parseInt(levelDir.substring(9));
            data.isOverload = true;
        } else {
            throw new IOException("Unrecognized load level: " + levelDir);
        }
        if (data.rps < 1) throw new IOException("Load level must be positive");

        // A repetition may contain multiple instance directories.
        while (idx < parts.length) {
            String runOrInstance = parts[idx++];
            if (runOrInstance.startsWith("run_")) {
                if (data.runNumber >= 0 || data.instanceId >= 0) throw new IOException("Invalid run directory order");
                data.runNumber = Integer.parseInt(runOrInstance.substring(4));
                if (data.runNumber < 0) throw new IOException("Negative run ID");
            } else if (runOrInstance.startsWith("instance_")) {
                if (data.instanceId >= 0) throw new IOException("Duplicate instance directory");
                data.instanceId = Integer.parseInt(runOrInstance.substring(9));
                if (data.instanceId < 0) throw new IOException("Negative instance ID");
            } else {
                throw new IOException("Unrecognized run directory: " + runOrInstance);
            }
        }

        // Find HDR histogram file
        Path hdrPath = summaryPath.getParent().resolve("hdr.hlog");
        if (Files.exists(hdrPath)) {
            data.hdrPath = hdrPath;
        }

        return data;
    }

    private RunData readSummary(Path summaryPath) throws Exception {
        // Read summary.json to get metadata
        SummaryWriter.SummaryData summary;
        boolean countsPresent;
        try (FileReader reader = new FileReader(summaryPath.toFile())) {
            JsonObject document = JsonParser.parseReader(reader).getAsJsonObject();
            countsPresent = document.has("totalRequests") && document.has("successfulRequests")
                    && document.has("failedRequests");
            summary = gson.fromJson(document, SummaryWriter.SummaryData.class);
            if (summary == null || summary.latencyMs == null) {
                throw new IOException("Missing summary or latency metrics");
            }
            requireNumbers(document, "attemptedRps", "achievedThroughputRps", "errorRate");
            requireNumbers(document.getAsJsonObject("latencyMs"), "p50", "p95", "p99", "p999", "max");
            if (summary.errorRate > 1) throw new IOException("Invalid error rate");
            if (countsPresent) {
                long total = document.get("totalRequests").getAsBigDecimal().longValueExact();
                long success = document.get("successfulRequests").getAsBigDecimal().longValueExact();
                long failed = document.get("failedRequests").getAsBigDecimal().longValueExact();
                if (total < 0 || success < 0 || failed < 0 || Math.addExact(success, failed) != total) {
                    throw new IOException("Invalid request counts");
                }
                if (success == 0) throw new IOException("No successful operations with latency samples");
            } else if (document.has("totalRequests") || document.has("successfulRequests")
                    || document.has("failedRequests")) {
                throw new IOException("Incomplete request counts");
            }
        }
        
        RunData data = new RunData();
        data.summaryPath = summaryPath;
        data.summary = summary;
        data.countsPresent = countsPresent;
        return data;
    }

    private void requireNumbers(JsonObject object, String... names) throws IOException {
        for (String name : names) {
            if (!object.has(name) || !object.get(name).isJsonPrimitive()
                    || !object.getAsJsonPrimitive(name).isNumber()) {
                throw new IOException("Missing or invalid metric: " + name);
            }
            double value = object.get(name).getAsDouble();
            if (!Double.isFinite(value) || value < 0) {
                throw new IOException("Invalid metric: " + name);
            }
        }
    }
    
    private String generateGroupKey(RunData data) {
        // Group by timestamp, SUT, workload, and RPS level
        return String.format("%s/%s/%s/%s_%d", data.timestamp, data.sut, data.workload,
                data.isOverload ? "overload" : "rps", data.rps);
    }
    
    private AggregatedResult aggregateRuns(String key, List<RunData> runs) throws Exception {
        AggregatedResult result = new AggregatedResult();
        
        String[] parts = key.split("/");
        result.timestamp = parts[0];
        result.sut = parts[1];
        result.workload = parts[2];
        result.level = parts[3].substring(0, parts[3].lastIndexOf('_'));
        result.rps = Integer.parseInt(parts[3].substring(parts[3].lastIndexOf('_') + 1));

        Map<Integer, List<RunData>> repetitions = runs.stream()
                .collect(Collectors.groupingBy(run -> run.runNumber, TreeMap::new, Collectors.toList()));
        if (repetitions.size() > 1 && repetitions.containsKey(-1)) {
            throw new IOException("Cannot combine runs with and without repetition IDs: " + key);
        }
        List<AggregatedResult> perRun = new ArrayList<>();
        for (List<RunData> repetition : repetitions.values()) {
            AggregatedResult one = new AggregatedResult();
            if (repetition.stream().anyMatch(run -> run.instanceId >= 0)) {
                Set<Integer> instances = new HashSet<>();
                int expectedInstances = -1;
                for (RunData run : repetition) {
                    if (run.instanceId < 0 || !instances.add(run.instanceId)) {
                        throw new IOException("Missing or duplicate instance ID in " + key);
                    }
                    if (run.summary.runInfo == null || run.summary.runInfo.totalInstances < 1) {
                        throw new IOException("Missing expected instance count in " + run.summaryPath);
                    }
                    if (run.instanceId >= run.summary.runInfo.totalInstances
                            || run.summary.runInfo.instanceId != run.instanceId) {
                        throw new IOException("Invalid or mismatched instance ID in " + run.summaryPath);
                    }
                    if (expectedInstances != -1 && expectedInstances != run.summary.runInfo.totalInstances) {
                        throw new IOException("Inconsistent expected instance counts in " + key);
                    }
                    expectedInstances = run.summary.runInfo.totalInstances;
                }
                if (repetition.size() != expectedInstances) {
                    throw new IOException("Incomplete instance set in " + key + ": expected "
                            + expectedInstances + ", found " + repetition.size());
                }
            } else if (repetition.size() > 1) {
                throw new IOException("Missing instance IDs in " + key);
            } else if (repetition.get(0).summary.runInfo != null
                    && repetition.get(0).summary.runInfo.totalInstances > 1) {
                throw new IOException("Missing instance directories in " + key);
            }
            if (repetition.size() > 1) {
                aggregateInstances(one, repetition);
            } else {
                RunData run = repetition.get(0);
                one.attemptedRps = run.summary.attemptedRps;
                one.achievedRps = run.summary.achievedThroughputRps;
                one.errorRate = run.summary.errorRate;
                one.p50 = run.summary.latencyMs.p50;
                one.p95 = run.summary.latencyMs.p95;
                one.p99 = run.summary.latencyMs.p99;
                one.p999 = run.summary.latencyMs.p999;
                one.max = run.summary.latencyMs.max;
            }
            perRun.add(one);
        }
        result.numRuns = perRun.size();
        return aggregateRepetitions(result, perRun);
    }
    
    private AggregatedResult aggregateInstances(AggregatedResult result, List<RunData> runs) throws Exception {
        logger.info("Aggregating {} instances", runs.size());
        
        // Sum throughput and errors across instances
        double totalAttemptedRps = 0;
        double totalAchievedRps = 0;
        long totalErrors = 0;
        long totalCompleted = 0;
        
        for (RunData run : runs) {
            totalAttemptedRps += run.summary.attemptedRps;
            totalAchievedRps += run.summary.achievedThroughputRps;
            
            if (!run.countsPresent) {
                throw new IOException("Missing request counts in " + run.summaryPath);
            }
            totalCompleted = Math.addExact(totalCompleted, run.summary.totalRequests);
            totalErrors = Math.addExact(totalErrors, run.summary.failedRequests);
        }
        
        result.attemptedRps = totalAttemptedRps;
        result.achievedRps = totalAchievedRps;
        if (totalCompleted == 0) throw new IOException("No completed operations to aggregate");
        result.errorRate = (double) totalErrors / totalCompleted;
        
        // Merge HDR histograms for correct percentiles
        List<Path> hdrPaths = runs.stream()
            .filter(r -> r.hdrPath != null)
            .map(r -> r.hdrPath)
            .collect(Collectors.toList());
        
        if (hdrPaths.size() != runs.size()) {
            throw new IOException("Every instance must provide an HDR histogram");
        }
        List<Long> expectedCounts = runs.stream()
            .map(r -> r.summary.successfulRequests)
            .collect(Collectors.toList());
        Histogram merged = HistogramAggregator.aggregateHistogramLogs(hdrPaths, expectedCounts);
        result.p50 = merged.getValueAtPercentile(50.0) / 1000.0;
        result.p95 = merged.getValueAtPercentile(95.0) / 1000.0;
        result.p99 = merged.getValueAtPercentile(99.0) / 1000.0;
        result.p999 = merged.getValueAtPercentile(99.9) / 1000.0;
        result.max = merged.getMaxValue() / 1000.0;
        
        return result;
    }
    
    private AggregatedResult aggregateRepetitions(AggregatedResult result, List<AggregatedResult> runs) {
        logger.info("Aggregating {} repetitions", runs.size());
        
        // Compute median and IQR for each metric
        List<Double> achievedRpsList = runs.stream()
            .map(r -> r.achievedRps)
            .collect(Collectors.toList());
        List<Double> errorRates = runs.stream()
            .map(r -> r.errorRate)
            .collect(Collectors.toList());
        List<Double> p50s = runs.stream()
            .map(r -> r.p50)
            .collect(Collectors.toList());
        List<Double> p95s = runs.stream()
            .map(r -> r.p95)
            .collect(Collectors.toList());
        List<Double> p99s = runs.stream()
            .map(r -> r.p99)
            .collect(Collectors.toList());
        List<Double> p999s = runs.stream()
            .map(r -> r.p999)
            .collect(Collectors.toList());
        
        result.achievedRps = computeMedian(achievedRpsList);
        result.attemptedRps = computeMedian(runs.stream().map(r -> r.attemptedRps).collect(Collectors.toList()));
        result.achievedRpsIQR = computeIQR(achievedRpsList);
        
        result.errorRate = computeMedian(errorRates);
        result.errorRateIQR = computeIQR(errorRates);
        
        result.p50 = computeMedian(p50s);
        result.p50IQR = computeIQR(p50s);
        
        result.p95 = computeMedian(p95s);
        result.p95IQR = computeIQR(p95s);
        
        result.p99 = computeMedian(p99s);
        result.p99IQR = computeIQR(p99s);
        
        result.p999 = computeMedian(p999s);
        result.p999IQR = computeIQR(p999s);
        result.max = computeMedian(runs.stream().map(r -> r.max).collect(Collectors.toList()));
        
        return result;
    }
    
    private double computeMedian(List<Double> values) {
        if (values.isEmpty()) return 0.0;
        
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        
        int size = sorted.size();
        if (size % 2 == 0) {
            return (sorted.get(size / 2 - 1) + sorted.get(size / 2)) / 2.0;
        } else {
            return sorted.get(size / 2);
        }
    }
    
    private double computeIQR(List<Double> values) {
        if (values.size() < 2) return 0.0;
        
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        
        int size = sorted.size();
        int q1Index = Math.max(0, size / 4);
        int q3Index = Math.min(size - 1, 3 * size / 4);
        
        double q1 = sorted.get(q1Index);
        double q3 = sorted.get(q3Index);
        
        return q3 - q1;
    }
    
    private void writeSummaryCsv(List<AggregatedResult> results) throws Exception {
        Path outputPath = Paths.get(outputFile);
        Files.createDirectories(outputPath.toAbsolutePath().getParent());
        
        try (FileWriter writer = new FileWriter(outputPath.toFile())) {
            // Write header
            writer.write("timestamp,sut,workload,rps,num_runs,");
            writer.write("attempted_rps,achieved_rps,achieved_rps_iqr,");
            writer.write("error_rate,error_rate_iqr,");
            writer.write("p50_ms,p50_iqr,p95_ms,p95_iqr,p99_ms,p99_iqr,p999_ms,p999_iqr,max_ms,scenario\n");
            
            // Write data rows
            for (AggregatedResult result : results) {
                writer.write(String.format(Locale.ROOT, "%s,%s,%s,%d,%d,",
                    csv(result.timestamp), csv(result.sut), csv(result.workload), result.rps, result.numRuns));
                writer.write(String.format(Locale.ROOT, "%.2f,%.2f,%.2f,",
                    result.attemptedRps, result.achievedRps, result.achievedRpsIQR));
                writer.write(String.format(Locale.ROOT, "%.17g,%.17g,",
                    result.errorRate, result.errorRateIQR));
                writer.write(String.format(Locale.ROOT, "%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%.9f,%s%n",
                    result.p50, result.p50IQR,
                    result.p95, result.p95IQR,
                    result.p99, result.p99IQR,
                    result.p999, result.p999IQR,
                    result.max, result.level));
            }

        }
        
        logger.info("Wrote {} aggregated results to: {}", results.size(), outputPath);
    }

    private String csv(String value) {
        if (value.indexOf(',') < 0 && value.indexOf('"') < 0
                && value.indexOf('\n') < 0 && value.indexOf('\r') < 0) {
            return value;
        }
        return "\"" + value.replace("\"", "\"\"") + "\"";
    }
    
    private static class RunData {
        Path summaryPath;
        Path hdrPath;
        SummaryWriter.SummaryData summary;
        boolean countsPresent;
        String timestamp;
        String sut;
        String workload;
        int rps;
        int runNumber = -1;
        int instanceId = -1;
        boolean isOverload;
    }
    
    private static class AggregatedResult {
        String timestamp;
        String sut;
        String workload;
        String level;
        int rps;
        int numRuns;
        
        // Aggregated metrics
        double attemptedRps;
        double achievedRps;
        double achievedRpsIQR;
        double errorRate;
        double errorRateIQR;
        
        // Latency percentiles
        double p50;
        double p50IQR;
        double p95;
        double p95IQR;
        double p99;
        double p99IQR;
        double p999;
        double p999IQR;
        double max;
    }
}
