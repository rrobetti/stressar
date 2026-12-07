package com.bench.plan;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PortablePlanTest {
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static final String PLAN =
            "schemaVersion: 1\nname: Mixed\nworkload:\n  mode: OPEN_LOOP\n" +
            "  distribution:\n    - {queryGroup: fast, weight: 90}\n" +
            "    - {queryGroup: heavy, weight: 10}\nsteps:\n" +
            "  - {type: WARMUP, targetRps: 10, durationSeconds: 30}\n" +
            "  - {type: LOAD, targetRps: 10, durationSeconds: 5}\n" +
            "  - {type: LOAD, targetRps: 50, durationSeconds: 20}\n" +
            "  - {type: LOAD, targetRps: 100, durationSeconds: 5}\n" +
            "  - {type: LOAD, targetRps: 5, durationSeconds: 60}\n";

    private Path input(String text) throws Exception {
        Path path = temp.newFile().toPath();
        Files.write(path, text.getBytes(StandardCharsets.UTF_8));
        return path;
    }

    @Test
    public void roundTripsBetweenYamlAndJson() throws Exception {
        PortablePlan plan = PortablePlan.read(input(PLAN));
        assertEquals("Mixed", plan.name());
        assertEquals(5, plan.stepCount());
        assertEquals(120, plan.durationSeconds());
        Path json = temp.getRoot().toPath().resolve("plan.json");
        Path yaml = temp.getRoot().toPath().resolve("plan.yaml");
        plan.write(json);
        PortablePlan.read(json).write(yaml);
        assertEquals(new String(Files.readAllBytes(json), StandardCharsets.UTF_8),
                jsonAgain(PortablePlan.read(yaml)));
        assertThrows(java.nio.file.FileAlreadyExistsException.class, () -> plan.write(json));
    }

    private String jsonAgain(PortablePlan plan) throws Exception {
        Path result = temp.getRoot().toPath().resolve("again.json");
        plan.write(result);
        return new String(Files.readAllBytes(result), StandardCharsets.UTF_8);
    }

    @Test
    public void rejectsInvalidAndUnknownFields() throws Exception {
        rejects(PLAN.replace("schemaVersion: 1", "schemaVersion: 2"), "schemaVersion");
        rejects(PLAN.replace("weight: 10", "weight: 0"), "weight");
        rejects(PLAN.replace("queryGroup: heavy", "queryGroup: fast"), "duplicate queryGroup");
        rejects(PLAN.replace("durationSeconds: 5", "durationSeconds: 1.5"), "durationSeconds");
        rejects(PLAN.replace("type: LOAD", "type: RESTART"), "unsupported type");
        rejects(PLAN.replace("name: Mixed", "name: Mixed\npassword: secret"), "unknown field");
        rejects(PLAN.replace("name: Mixed", "name: Mixed\nname: Other"), "duplicate key");
    }

    @Test
    public void rejectsOverflowAndUnsafeYaml() throws Exception {
        rejects(PLAN.replace("durationSeconds: 30", "durationSeconds: 9223372036854775807"),
                "Total duration");
        rejects(PLAN.replace("name: Mixed", "name: !!java.net.URL [http://example.com]"), "tag");
    }

    private void rejects(String text, String expected) throws Exception {
        Exception exception = assertThrows(Exception.class, () -> PortablePlan.read(input(text)));
        assertTrue(exception.toString(), exception.toString().toLowerCase().contains(expected.toLowerCase()));
    }
}
