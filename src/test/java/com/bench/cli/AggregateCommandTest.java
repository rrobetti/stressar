package com.bench.cli;

import com.bench.metrics.SummaryWriter;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.HdrHistogram.Histogram;
import org.HdrHistogram.HistogramLogWriter;
import org.junit.Rule;
import org.junit.Test;
import org.junit.Assume;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

import java.io.PrintStream;
import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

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

    @Test
    public void aggregatesAnsibleReplicaDirectories() throws Exception {
        Path root = temp.newFolder("ansible").toPath();
        Path first = writeInstance(root, "run_1/instance_0", 2, 100, 1, 1000).getParent();
        Path second = writeInstance(root, "run_1/instance_1", 2, 1, 9, 100000).getParent();
        Files.move(first, root.resolve("replica-0"));
        Files.move(second, root.resolve("replica-1"));
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertEquals(0, new CommandLine(new BenchmarkCLI()).execute("aggregate", "--replica-dir",
                root.toString(), "--output-file", output.toString()));
        String[] row = Files.readAllLines(output).get(1).split(",");
        assertEquals(10.0 / 111, Double.parseDouble(row[8]), 0.0000000001);
        assertEquals(1.0, Double.parseDouble(row[12]), 0.01);
    }

    @Test
    public void rejectsReplicaDirectoriesWithDifferentWorkloads() throws Exception {
        Path root = temp.newFolder("ansible").toPath();
        Path first = writeInstance(root, "run_1/instance_0", 2, 10, 0, 1000).getParent();
        Path second = writeInstance(root, "run_1/instance_1", 2, 10, 0, 1000).getParent();
        Path summary = second.resolve("summary.json");
        JsonObject document = JsonParser.parseString(Files.readString(summary)).getAsJsonObject();
        document.getAsJsonObject("runInfo").addProperty("workload", "different");
        Files.writeString(summary, document.toString());
        Files.move(first, root.resolve("replica-0"));
        Files.move(second, root.resolve("replica-1"));
        Path output = temp.getRoot().toPath().resolve("summary.csv");
        assertTrue(new CommandLine(new BenchmarkCLI()).execute("aggregate", "--replica-dir",
                root.toString(), "--output-file", output.toString()) != 0);
        assertFalse(Files.exists(output));
    }

    @Test
    public void reportUsesMergedPercentilesAndFailsOnMissingHistogram() throws Exception {
        Process check;
        try {
            check = new ProcessBuilder("jq", "--version").start();
        } catch (java.io.IOException e) {
            Assume.assumeNoException("jq is required for the report integration test", e);
            return;
        }
        Assume.assumeTrue(check.waitFor() == 0);
        Path root = temp.newFolder("report").toPath();
        Path first = writeInstance(root, "run_1/instance_0", 2, 100, 1, 1000).getParent();
        Path second = writeInstance(root, "run_1/instance_1", 2, 1, 9, 100000).getParent();
        Files.move(first, root.resolve("replica-0"));
        Files.move(second, root.resolve("replica-1"));

        List<String> entries = new ArrayList<>();
        for (ClassLoader loader = getClass().getClassLoader(); loader != null; loader = loader.getParent()) {
            if (loader instanceof URLClassLoader) {
                for (URL url : ((URLClassLoader) loader).getURLs()) {
                    if ("file".equals(url.getProtocol())) entries.add(Path.of(url.toURI()).toString());
                }
            }
        }
        entries.add(System.getProperty("java.class.path"));
        Path wrapper = temp.newFile("bench").toPath();
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        Files.writeString(wrapper, "#!/bin/sh\nexec " + shellQuote(java) + " -cp "
                + shellQuote(String.join(File.pathSeparator, entries))
                + " com.bench.cli.BenchmarkCLI \"$@\"\n");
        assertTrue(wrapper.toFile().setExecutable(true));
        Path report = root.resolve("report.md");
        ProcessBuilder command = new ProcessBuilder("bash", "ansible/scripts/generate_report.sh",
                root.toString(), report.toString(), "5", "0.05").redirectErrorStream(true);
        command.environment().put("STRESSAR_BENCH_BINARY", wrapper.toString());
        Process process = command.start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 0, process.waitFor());
        String text = Files.readString(report);
        assertTrue(text.contains("| p95 latency | < 5 ms | ✅ PASS (1.000000000 ms) |"));
        assertTrue(text.contains("| Error rate | < 5.0% | ❌ FAIL (9.01%) |"));

        Files.delete(root.resolve("replica-1/hdr.hlog"));
        Path invalidReport = root.resolve("invalid.md");
        command.command().set(3, invalidReport.toString());
        process = command.start();
        output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(output, process.waitFor() != 0);
        assertFalse(Files.exists(invalidReport));
    }

    private String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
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
        summary.runInfo.sut = "hikari";
        summary.runInfo.workload = "workload";
        summary.runInfo.loadMode = "open-loop";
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
