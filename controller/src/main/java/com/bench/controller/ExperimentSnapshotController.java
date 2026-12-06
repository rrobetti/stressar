package com.bench.controller;

import com.bench.plan.SqlWorkloadMixConfig;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api")
class ExperimentSnapshotController {
    private static final long MAX_DOCUMENT_BYTES = 16L * 1024 * 1024;
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final JdbcTemplate db;
    private final ObjectMapper json;

    ExperimentSnapshotController(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Summary(UUID id, UUID experimentId, String experimentName, String capturedAt) {}
    record Source(UUID id, String name, String description, UUID planId) {}
    record Machine(UUID id, String name, String host, int sshPort, String sshUsername,
                   JsonNode labels, JsonNode groups) {}
    record Environment(UUID id, JsonNode definition, List<Machine> machines) {}
    record SqlBinding(String queryGroup, UUID sqlWorkloadId, JsonNode definition) {}
    record Snapshot(int schemaVersion, UUID id, String capturedAt, Source experiment,
                    JsonNode plan, List<Environment> environments, List<SqlBinding> sqlBindings) {}
    private record ExperimentRow(UUID id, String name, String description, UUID planId, String plan) {}

    @GetMapping("/experiment-snapshots")
    List<Summary> list() {
        return db.query("SELECT id, experiment_id, experiment_name, captured_at FROM experiment_snapshots "
                        + "ORDER BY captured_at DESC, id",
                (rs, row) -> new Summary(rs.getObject("id", UUID.class), rs.getObject("experiment_id", UUID.class),
                        rs.getString("experiment_name"), rs.getString("captured_at")));
    }

    @GetMapping("/experiment-snapshots/{id}")
    JsonNode get(@PathVariable UUID id) {
        List<String> rows = db.query("SELECT document FROM experiment_snapshots WHERE id = ?",
                (rs, row) -> rs.getString(1), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Snapshot not found");
        return parseStoredJson(rows.get(0));
    }

    @GetMapping("/experiment-snapshots/{id}/sql-mix")
    ObjectNode sqlMix(@PathVariable UUID id) {
        JsonNode snapshot = get(id);
        JsonNode distribution = snapshot.path("plan").path("workload").path("distribution");
        JsonNode bindings = snapshot.path("sqlBindings");
        if (!distribution.isArray() || distribution.isEmpty() || !bindings.isArray())
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Snapshot lacks a workload distribution or SQL bindings");
        Map<String, JsonNode> definitions = new HashMap<>();
        for (JsonNode binding : bindings) {
            JsonNode group = binding.path("queryGroup");
            if (!group.isTextual() || !binding.path("definition").isObject()
                    || definitions.putIfAbsent(group.textValue(), binding.path("definition")) != null)
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Snapshot contains invalid SQL bindings");
        }
        ArrayNode groups = json.createArrayNode();
        for (JsonNode entry : distribution) {
            JsonNode name = entry.path("queryGroup");
            JsonNode weight = entry.path("weight");
            if (!name.isTextual() || !weight.isNumber())
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Snapshot contains an invalid workload group");
            JsonNode definition = definitions.remove(name.textValue());
            if (definition == null)
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Every workload group must have a SQL binding");
            long exactWeight;
            try {
                exactWeight = weight.decimalValue().longValueExact();
            } catch (ArithmeticException e) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Workload weight is not a supported integer", e);
            }
            ObjectNode group = groups.addObject();
            group.put("name", name.textValue());
            group.put("weight", exactWeight);
            group.set("sql", definition);
        }
        if (!definitions.isEmpty())
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Snapshot has bindings absent from its workload distribution");
        try {
            SqlWorkloadMixConfig.parse(json.convertValue(groups, List.class));
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, "Snapshot cannot be represented as a CLI SQL mix: " + e.getMessage(), e);
        }
        ObjectNode result = json.createObjectNode();
        result.put("type", "CUSTOM_SQL_MIX");
        result.set("sqlGroups", groups);
        return result;
    }

    @PostMapping("/experiments/{id}/snapshots")
    @Transactional(isolation = Isolation.SERIALIZABLE)
    ResponseEntity<Summary> create(@PathVariable UUID id) throws JsonProcessingException {
        String capturedAt = TIMESTAMP.format(Instant.now());
        List<ExperimentRow> experiments = db.query(
                "SELECT e.id, e.name, e.description, e.plan_id, p.document FROM experiments e "
                        + "JOIN plans p ON p.id = e.plan_id WHERE e.id = ?",
                (rs, row) -> new ExperimentRow(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("description"), rs.getObject("plan_id", UUID.class), rs.getString("document")), id);
        if (experiments.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
        ExperimentRow experiment = experiments.get(0);
        List<UUID> environmentIds = db.query(
                "SELECT environment_id FROM experiment_environments WHERE experiment_id = ? ORDER BY position",
                (rs, row) -> rs.getObject(1, UUID.class), id);
        if (environmentIds.isEmpty()) throw new IllegalStateException("Stored experiment has no environments");

        long bytes = size(experiment.plan());
        List<Environment> environments = new ArrayList<>();
        for (UUID environmentId : environmentIds) {
            String definition = db.queryForObject("SELECT document FROM environments WHERE id = ?",
                    String.class, environmentId);
            if (definition == null) throw new IllegalStateException("Stored environment has no definition");
            bytes += size(definition);
            if (bytes > MAX_DOCUMENT_BYTES)
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Snapshot exceeds 16 MiB");
            List<Machine> machines = db.query(
                    "SELECT m.id, m.name, m.host, m.ssh_port, m.ssh_username, m.labels, m.machine_groups "
                            + "FROM environment_machines em JOIN machines m ON m.id = em.machine_id "
                            + "WHERE em.environment_id = ? ORDER BY m.id",
                    (rs, row) -> new Machine(rs.getObject("id", UUID.class), rs.getString("name"),
                            rs.getString("host"), rs.getInt("ssh_port"), rs.getString("ssh_username"),
                            parseStoredJson(rs.getString("labels")), parseStoredJson(rs.getString("machine_groups"))),
                    environmentId);
            for (Machine machine : machines) {
                bytes += size(machine.name()) + size(machine.host()) + size(machine.sshUsername())
                        + size(machine.labels().toString()) + size(machine.groups().toString());
                if (bytes > MAX_DOCUMENT_BYTES)
                    throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Snapshot exceeds 16 MiB");
            }
            environments.add(new Environment(environmentId, parseStoredJson(definition), machines));
        }
        List<SqlBinding> bindings = new ArrayList<>();
        List<ExperimentSqlBindingController.Binding> bindingReferences = db.query(
                "SELECT query_group, sql_workload_id FROM experiment_sql_bindings WHERE experiment_id = ? ORDER BY query_group",
                (rs, row) -> new ExperimentSqlBindingController.Binding(rs.getString(1), rs.getObject(2, UUID.class)), id);
        for (ExperimentSqlBindingController.Binding binding : bindingReferences) {
            String definition = db.queryForObject("SELECT document FROM sql_workloads WHERE id = ?",
                    String.class, binding.sqlWorkloadId());
            if (definition == null) throw new IllegalStateException("Stored SQL workload has no definition");
            bytes += size(binding.queryGroup()) + size(definition);
            if (bytes > MAX_DOCUMENT_BYTES)
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Snapshot exceeds 16 MiB");
            bindings.add(new SqlBinding(binding.queryGroup(), binding.sqlWorkloadId(), parseStoredJson(definition)));
        }
        UUID snapshotId = UUID.randomUUID();
        Snapshot snapshot = new Snapshot(1, snapshotId, capturedAt,
                new Source(id, experiment.name(), experiment.description(), experiment.planId()),
                parseStoredJson(experiment.plan()), environments, bindings);
        String document = json.writeValueAsString(snapshot);
        if (size(document) > MAX_DOCUMENT_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Snapshot exceeds 16 MiB");
        db.update("INSERT INTO experiment_snapshots (id, experiment_id, experiment_name, captured_at, document) "
                        + "VALUES (?, ?, ?, ?, ?)", snapshotId, id, experiment.name(), capturedAt, document);
        return ResponseEntity.status(HttpStatus.CREATED).body(new Summary(snapshotId, id, experiment.name(), capturedAt));
    }

    @DeleteMapping("/experiment-snapshots/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (db.update("DELETE FROM experiment_snapshots WHERE id = ?", id) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Snapshot not found");
        return ResponseEntity.noContent().build();
    }

    private JsonNode parseStoredJson(String document) {
        try {
            JsonNode result = json.readTree(document);
            if (result == null) throw new IllegalStateException("Empty stored JSON");
            return result;
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored JSON", e);
        }
    }

    private static int size(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }
}
