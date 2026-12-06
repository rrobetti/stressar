package com.bench.controller;

import com.bench.plan.SqlWorkloadMixConfig;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "spring.datasource.url=jdbc:h2:mem:experiment-snapshots;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class ExperimentSnapshotControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired DataSource dataSource;
    @Autowired PlatformTransactionManager transactions;

    @Test
    void snapshotsInputsAndRetainsThemAfterEditsAndDeletion() throws Exception {
        UUID machine = UUID.randomUUID();
        UUID plan = UUID.randomUUID();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        UUID workload = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username, labels) VALUES (?, ?, ?, ?, ?, ?)",
                machine, "node", "old-host", 22, "bench", "[\"test\"]");
        db.update("INSERT INTO plans (id, name, duration_seconds, document) VALUES (?, ?, ?, ?)",
                plan, "plan", 1, "{\"name\":\"old plan\"}");
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                first, "first", 1, "{\"name\":\"first\"}");
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                second, "second", 0, "{\"name\":\"second\"}");
        db.update("INSERT INTO environment_machines (environment_id, machine_id) VALUES (?, ?)", first, machine);
        db.update("INSERT INTO experiments (id, name, description, plan_id) VALUES (?, ?, ?, ?)",
                experiment, "comparison", "description", plan);
        db.update("INSERT INTO experiment_environments VALUES (?, ?, ?)", experiment, second, 0);
        db.update("INSERT INTO experiment_environments VALUES (?, ?, ?)", experiment, first, 1);
        db.update("INSERT INTO sql_workloads VALUES (?, ?, ?, ?)", workload, "read", 1, "{\"name\":\"old SQL\"}");
        db.update("INSERT INTO experiment_sql_bindings VALUES (?, ?, ?)", experiment, "read", workload);
        String created = mvc.perform(post("/api/experiments/" + experiment + "/snapshots")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = json.readTree(created).path("id").asText();
        db.update("UPDATE plans SET document = ? WHERE id = ?", "{\"name\":\"new plan\"}", plan);
        db.update("UPDATE machines SET host = ? WHERE id = ?", "new-host", machine);
        db.update("UPDATE sql_workloads SET document = ? WHERE id = ?", "{\"name\":\"new SQL\"}", workload);
        db.update("DELETE FROM experiments WHERE id = ?", experiment);
        String saved = mvc.perform(get("/api/experiment-snapshots/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.plan.name").value("old plan"))
                .andExpect(jsonPath("$.experiment.id").value(experiment.toString()))
                .andExpect(jsonPath("$.environments[0].id").value(second.toString()))
                .andExpect(jsonPath("$.environments[1].id").value(first.toString()))
                .andExpect(jsonPath("$.environments[1].machines[0].host").value("old-host"))
                .andExpect(jsonPath("$.environments[1].machines[0].labels[0]").value("test"))
                .andExpect(jsonPath("$.sqlBindings[0].queryGroup").value("read"))
                .andExpect(jsonPath("$.sqlBindings[0].definition.name").value("old SQL"))
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(saved);
        assertEquals(1, node.path("schemaVersion").intValue());
        assertFalse(node.path("environments").get(1).path("machines").get(0).has("password"));
        mvc.perform(get("/api/experiment-snapshots").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.id == '" + id + "')].experimentName").exists());
        mvc.perform(delete("/api/experiment-snapshots/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/experiment-snapshots/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void requiresAuthenticationAndCsrfAndRejectsMissingExperiment() throws Exception {
        mvc.perform(get("/api/experiment-snapshots")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/experiments/" + UUID.randomUUID() + "/snapshots")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/experiments/" + UUID.randomUUID() + "/snapshots")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void previewsSqlMixFromImmutableSnapshotWithoutExecutingIt() throws Exception {
        UUID snapshot = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        String sql = "{\"schemaVersion\":1,\"name\":\"read\",\"statements\":[{\"name\":\"query\","
                + "\"sql\":\"SELECT ?\",\"parameters\":[{\"type\":\"LONG\",\"value\":9223372036854775807}]}]}";
        String document = "{\"plan\":{\"workload\":{\"distribution\":[{\"queryGroup\":\"read\",\"weight\":3.0},"
                + "{\"queryGroup\":\"write\",\"weight\":1}]}},\"sqlBindings\":["
                + "{\"queryGroup\":\"write\",\"definition\":" + sql + "},"
                + "{\"queryGroup\":\"read\",\"definition\":" + sql + "}]}";
        db.update("INSERT INTO experiment_snapshots VALUES (?, ?, ?, ?, ?)",
                snapshot, experiment, "preview", "2026-01-01T00:00:00.000000000Z", document);
        mvc.perform(get("/api/experiment-snapshots/" + snapshot + "/sql-mix"))
                .andExpect(status().isUnauthorized());
        String result = mvc.perform(get("/api/experiment-snapshots/" + snapshot + "/sql-mix")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.type").value("CUSTOM_SQL_MIX"))
                .andExpect(jsonPath("$.sqlGroups[0].name").value("read"))
                .andExpect(jsonPath("$.sqlGroups[0].weight").value(3))
                .andExpect(jsonPath("$.sqlGroups[1].name").value("write"))
                .andReturn().getResponse().getContentAsString();
        JsonNode node = json.readTree(result);
        assertEquals(Long.MAX_VALUE, node.path("sqlGroups").get(0).path("sql").path("statements")
                .get(0).path("parameters").get(0).path("value").longValue());
        assertEquals(4, SqlWorkloadMixConfig.parse(json.convertValue(node.path("sqlGroups"), List.class)).getTotalWeight());
    }

    @Test
    void refusesIncompleteOrUnrepresentableSqlMixSnapshots() throws Exception {
        UUID experiment = UUID.randomUUID();
        String sql = "{\"name\":\"read\",\"statements\":[{\"name\":\"query\",\"sql\":\"SELECT 1\"}]}";
        for (String document : List.of(
                "{\"plan\":{\"workload\":{\"distribution\":[{\"queryGroup\":\"read\",\"weight\":1}]}}}",
                "{\"plan\":{\"workload\":{\"distribution\":[{\"queryGroup\":\"read\",\"weight\":1}]}},\"sqlBindings\":[]}",
                "{\"plan\":{\"workload\":{\"distribution\":[{\"queryGroup\":\"read\",\"weight\":9223372036854775807},"
                        + "{\"queryGroup\":\"write\",\"weight\":1}]}},\"sqlBindings\":["
                        + "{\"queryGroup\":\"read\",\"definition\":" + sql + "},"
                        + "{\"queryGroup\":\"write\",\"definition\":" + sql + "}]}")) {
            UUID snapshot = UUID.randomUUID();
            db.update("INSERT INTO experiment_snapshots VALUES (?, ?, ?, ?, ?)",
                    snapshot, experiment, "incomplete", "2026-01-01T00:00:00.000000000Z", document);
            mvc.perform(get("/api/experiment-snapshots/" + snapshot + "/sql-mix")
                            .with(httpBasic("admin", "test-password-123")))
                    .andExpect(status().isUnprocessableEntity());
        }
        mvc.perform(get("/api/experiment-snapshots/" + UUID.randomUUID() + "/sql-mix")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsOversizedSnapshotsWithoutPersistingThem() throws Exception {
        UUID plan = UUID.randomUUID();
        UUID environment = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        db.update("INSERT INTO plans (id, name, duration_seconds, document) VALUES (?, ?, ?, ?)",
                plan, "plan", 1, "{\"data\":\"" + "x".repeat(16 * 1024 * 1024) + "\"}");
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                environment, "environment", 0, "{}");
        db.update("INSERT INTO experiments (id, name, plan_id) VALUES (?, ?, ?)", experiment, "large", plan);
        db.update("INSERT INTO experiment_environments VALUES (?, ?, ?)", experiment, environment, 0);
        mvc.perform(post("/api/experiments/" + experiment + "/snapshots")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isPayloadTooLarge());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM experiment_snapshots WHERE experiment_id = ?",
                Integer.class, experiment));
    }

    @Test
    void concurrentEditsCannotMixVersionsInOneSnapshot() throws Exception {
        UUID plan = UUID.randomUUID();
        UUID environment = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        UUID workload = UUID.randomUUID();
        db.update("INSERT INTO plans (id, name, duration_seconds, document) VALUES (?, ?, ?, ?)",
                plan, "plan", 1, "{\"version\":\"old\"}");
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                environment, "environment", 0, "{\"version\":\"old\"}");
        db.update("INSERT INTO experiments (id, name, plan_id) VALUES (?, ?, ?)", experiment, "concurrent", plan);
        db.update("INSERT INTO experiment_environments VALUES (?, ?, ?)", experiment, environment, 0);
        db.update("INSERT INTO sql_workloads VALUES (?, ?, ?, ?)", workload, "read", 1, "{\"version\":\"old\"}");
        db.update("INSERT INTO experiment_sql_bindings VALUES (?, ?, ?)", experiment, "read", workload);
        CountDownLatch planRead = new CountDownLatch(1);
        CountDownLatch continueCapture = new CountDownLatch(1);
        JdbcTemplate pausingDb = new JdbcTemplate(dataSource) {
            @Override
            public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
                List<T> result = super.query(sql, mapper, args);
                if (sql.startsWith("SELECT e.id, e.name, e.description, e.plan_id, p.document")) {
                    planRead.countDown();
                    try {
                        if (!continueCapture.await(5, TimeUnit.SECONDS))
                            throw new IllegalStateException("Timed out waiting for concurrent edit");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                }
                return result;
            }
        };
        TransactionTemplate snapshotTransaction = new TransactionTemplate(transactions);
        snapshotTransaction.setIsolationLevel(TransactionDefinition.ISOLATION_SERIALIZABLE);
        ExperimentSnapshotController controller = new ExperimentSnapshotController(pausingDb, json);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> snapshotTransaction.execute(status -> {
                try {
                    return controller.create(experiment).getBody();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            }));
            assertTrue(planRead.await(5, TimeUnit.SECONDS));
            new TransactionTemplate(transactions).executeWithoutResult(status -> {
                db.update("UPDATE plans SET document = ? WHERE id = ?", "{\"version\":\"new\"}", plan);
                db.update("UPDATE environments SET document = ? WHERE id = ?", "{\"version\":\"new\"}", environment);
                db.update("UPDATE sql_workloads SET document = ? WHERE id = ?", "{\"version\":\"new\"}", workload);
            });
            continueCapture.countDown();
            var summary = future.get(5, TimeUnit.SECONDS);
            JsonNode snapshot = controller.get(summary.id());
            assertEquals("old", snapshot.path("plan").path("version").asText());
            assertEquals("old", snapshot.path("environments").get(0).path("definition").path("version").asText());
            assertEquals("old", snapshot.path("sqlBindings").get(0).path("definition").path("version").asText());
        } finally {
            continueCapture.countDown();
            executor.shutdownNow();
        }
    }
}
