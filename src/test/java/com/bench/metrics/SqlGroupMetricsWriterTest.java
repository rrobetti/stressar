package com.bench.metrics;

import com.bench.plan.SqlWorkloadMixConfig;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class SqlGroupMetricsWriterTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test
    public void reportsFailedIncompleteAndUnselectedGroupsWithoutInventingLatencies() throws Exception {
        Map<String, Object> sql = Map.of("name", "query", "statements",
                List.of(Map.of("name", "select", "sql", "SELECT 1")));
        SqlWorkloadMixConfig mix = SqlWorkloadMixConfig.parse(List.of(
                Map.of("name", "failed", "weight", 1, "sql", sql),
                Map.of("name", "unused", "weight", 1, "sql", sql)));
        MetricsCollector failed = new MetricsCollector();
        failed.recordAttempt();
        failed.recordAttempt();
        failed.recordError("SQLException", "sensitive details", 1000);
        Path output = temp.getRoot().toPath();
        SqlGroupMetricsWriter.write(output, mix, Map.of("failed", failed.getSnapshot()), 100, 200);
        String text = Files.readString(output.resolve("sql-groups.json"));
        JsonObject report = JsonParser.parseString(text).getAsJsonObject();
        JsonObject result = report.getAsJsonArray("groups").get(0).getAsJsonObject();
        assertEquals(2, result.get("attempted").getAsLong());
        assertEquals(1, result.get("failed").getAsLong());
        assertEquals(1, result.get("incomplete").getAsLong());
        assertEquals(20.0, result.get("attemptedRps").getAsDouble(), 0.0001);
        assertEquals(0.0, result.get("successfulRps").getAsDouble(), 0.0001);
        assertEquals(10.0, result.get("failedRps").getAsDouble(), 0.0001);
        assertEquals(1, result.getAsJsonObject("errorsByType").get("SQLException").getAsLong());
        assertTrue(result.get("p95Ms").isJsonNull());
        assertTrue(result.get("histogramFile").isJsonNull());
        assertTrue(!text.contains("sensitive details"));
        JsonObject unused = report.getAsJsonArray("groups").get(1).getAsJsonObject();
        assertEquals(0, unused.get("attempted").getAsLong());
        assertTrue(unused.get("p95Ms").isJsonNull());
        assertTrue(unused.get("histogramFile").isJsonNull());
        SqlGroupMetricsWriter.write(output, mix, Map.of(), 200, 200);
        JsonObject withoutDuration = JsonParser.parseString(Files.readString(output.resolve("sql-groups.json")))
                .getAsJsonObject().getAsJsonArray("groups").get(0).getAsJsonObject();
        assertTrue(withoutDuration.get("successfulRps").isJsonNull());
    }
}
