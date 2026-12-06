package com.bench.cli;

import com.bench.metrics.SummaryWriter;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.HdrHistogram.Histogram;
import org.HdrHistogram.HistogramLogWriter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class AggregateCommandTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void mergesReplicasBeforeCalculatingPercentilesAndUsesRealCounts() throws Exception {
        Path root = temp.newFolder("raw").toPath();
        writeInstance(root, "run_1/instance_0", 2, 100, 1, 1000);
        writeInstance(root, "run_1/instance_1", 2, 1, 9, 100000);
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertEquals(0, run(root, output));
        String[] row = Files.readAllLines(output).get(1).split(",");
        assertEquals("1", row[4]);
        assertEquals(10.0 / 111, Double.parseDouble(row[8]), 0.000001);
        assertEquals(1.0, Double.parseDouble(row[12]), 0.01);
    }

    @Test
    public void failsInsteadOfFabricatingResultsWhenHistogramIsMissing() throws Exception {
        Path root = temp.newFolder("raw").toPath();
        writeInstance(root, "run_1/instance_0", 2, 10, 0, 1000);
        Path missing = writeInstance(root, "run_1/instance_1", 2, 10, 0, 1000);
        Files.delete(missing);
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertTrue(run(root, output) != 0);
        assertFalse(Files.exists(output));
    }

    @Test
    public void failsWhenAReplicaIsAbsent() throws Exception {
        Path root = temp.newFolder("raw").toPath();
        writeInstance(root, "run_1/instance_0", 2, 10, 0, 1000);
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertTrue(run(root, output) != 0);
        assertFalse(Files.exists(output));
    }

    @Test
    public void summarizesRepetitionsSeparatelyFromInstances() throws Exception {
        Path root = temp.newFolder("raw").toPath();
        writeInstance(root, "run_1/instance_0", 1, 10, 0, 1000);
        writeInstance(root, "run_2/instance_0", 1, 10, 0, 3000);
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertEquals(0, run(root, output));
        String[] row = Files.readAllLines(output).get(1).split(",");
        assertEquals("2", row[4]);
        assertEquals(2.0, Double.parseDouble(row[12]), 0.01);
    }

    @Test
    public void keepsOverloadAndNormalLoadSeparate() throws Exception {
        Path root = temp.newFolder("raw").toPath();
        writeInstance(root, "run_1/instance_0", 1, 10, 0, 1000);
        Path normal = root.resolve("date/hikari/workload/rps_100/run_1");
        Path overload = root.resolve("date/hikari/workload/overload_100");
        Files.createDirectories(overload);
        Files.move(normal, overload.resolve("run_1"));
        writeInstance(root, "run_1/instance_0", 1, 10, 0, 3000);
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertEquals(0, run(root, output));
        String csv = Files.readString(output);
        assertEquals(3, csv.lines().count());
        assertTrue(csv.contains(",rps\n"));
        assertTrue(csv.contains(",overload\n"));
    }

    @Test
    public void rejectsMismatchBetweenSamplesAndSuccessfulRequests() throws Exception {
        Path root = temp.newFolder("raw").toPath();
        Path first = writeInstance(root, "run_1/instance_0", 2, 10, 0, 1000);
        Path histogram = writeInstance(root, "run_1/instance_1", 2, 10, 0, 1000);
        Path firstSummary = first.getParent().resolve("summary.json");
        JsonObject firstDocument = JsonParser.parseString(Files.readString(firstSummary)).getAsJsonObject();
        firstDocument.addProperty("successfulRequests", 11);
        firstDocument.addProperty("totalRequests", 11);
        Files.writeString(firstSummary, firstDocument.toString());
        Path summary = histogram.getParent().resolve("summary.json");
        JsonObject document = JsonParser.parseString(Files.readString(summary)).getAsJsonObject();
        document.addProperty("successfulRequests", 9);
        document.addProperty("totalRequests", 9);
        Files.writeString(summary, document.toString());
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertTrue(run(root, output) != 0);
        assertFalse(Files.exists(output));
    }

    private int run(Path root, Path output) {
        return new CommandLine(new BenchmarkCLI()).execute("aggregate", "--input-dir", root.toString(),
                "--output-file", output.toString());
    }

    private Path writeInstance(Path root, String suffix, int replicas, int successful, int failed,
                               int latencyMicros) throws Exception {
        Path directory = root.resolve("date/hikari/workload/rps_100").resolve(suffix);
        Files.createDirectories(directory);
        SummaryWriter.SummaryData summary = new SummaryWriter.SummaryData();
        summary.runInfo = new SummaryWriter.BenchmarkRunInfo();
        summary.runInfo.totalInstances = replicas;
        summary.runInfo.instanceId = Integer.parseInt(suffix.substring(suffix.lastIndexOf('_') + 1));
        summary.successfulRequests = successful;
        summary.failedRequests = failed;
        summary.totalRequests = successful + failed;
        summary.errorRate = (double) failed / summary.totalRequests;
        summary.achievedThroughputRps = successful;
        summary.attemptedRps = successful + failed;
        summary.latencyMs = new SummaryWriter.LatencyMetrics();
        summary.latencyMs.p50 = latencyMicros / 1000.0;
        summary.latencyMs.p95 = latencyMicros / 1000.0;
        summary.latencyMs.p99 = latencyMicros / 1000.0;
        summary.latencyMs.p999 = latencyMicros / 1000.0;
        summary.latencyMs.max = latencyMicros / 1000.0;
        Files.writeString(directory.resolve("summary.json"), new Gson().toJson(summary), StandardCharsets.UTF_8);
        Histogram histogram = new Histogram(60_000_000, 3);
        histogram.recordValueWithCount(latencyMicros, successful);
        Path path = directory.resolve("hdr.hlog");
        try (PrintStream stream = new PrintStream(Files.newOutputStream(path))) {
            HistogramLogWriter writer = new HistogramLogWriter(stream);
            writer.outputLogFormatVersion();
            writer.outputStartTime(System.currentTimeMillis());
            writer.outputLegend();
            writer.outputIntervalHistogram(histogram);
        }
        return path;
    }
}
