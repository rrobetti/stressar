package com.bench.controller;

import com.bench.plan.PortablePlan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/plans")
class PlanController {
    private static final int MAX_BYTES = 1_048_576;
    private final JdbcTemplate db;
    private final ObjectMapper json;

    PlanController(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Summary(UUID id, String name, long durationSeconds) {}

    @GetMapping
    List<Summary> list() {
        return db.query("SELECT id, name, duration_seconds FROM plans ORDER BY name, id",
                (rs, row) -> new Summary(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getLong("duration_seconds")));
    }

    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    JsonNode get(@PathVariable UUID id) throws IOException {
        return json.readTree(document(id));
    }

    @GetMapping(value = "/{id}/yaml", produces = "application/yaml")
    String getYaml(@PathVariable UUID id) {
        return PortablePlan.parse(document(id)).toYaml();
    }

    private String document(UUID id) {
        List<String> documents = db.query("SELECT document FROM plans WHERE id = ?",
                (rs, row) -> rs.getString(1), id);
        if (documents.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
        }
        return documents.get(0);
    }

    @PostMapping("/validate")
    Summary validate(HttpServletRequest request) throws IOException {
        PortablePlan plan = parse(request);
        return new Summary(null, plan.name(), plan.durationSeconds());
    }

    @PostMapping
    ResponseEntity<Summary> create(HttpServletRequest request) throws IOException {
        PortablePlan plan = parse(request);
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO plans (id, name, duration_seconds, document) VALUES (?, ?, ?, ?)",
                id, plan.name(), plan.durationSeconds(), plan.toJson());
        return ResponseEntity.status(HttpStatus.CREATED).body(new Summary(id, plan.name(), plan.durationSeconds()));
    }

    @PutMapping("/{id}")
    @Transactional
    Summary update(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        PortablePlan plan = parse(request);
        List<UUID> existing = db.query("SELECT id FROM plans WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), id);
        if (existing.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
        Set<String> groups = new HashSet<>();
        for (JsonNode group : json.readTree(plan.toJson()).path("workload").path("distribution"))
            groups.add(group.path("queryGroup").asText());
        List<String> boundGroups = db.query("SELECT DISTINCT b.query_group FROM experiment_sql_bindings b "
                        + "JOIN experiments e ON e.id = b.experiment_id WHERE e.plan_id = ?",
                (rs, row) -> rs.getString(1), id);
        if (!groups.containsAll(boundGroups))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Remove experiment SQL bindings before removing their workload groups");
        int rows = db.update("UPDATE plans SET name = ?, duration_seconds = ?, document = ? WHERE id = ?",
                plan.name(), plan.durationSeconds(), plan.toJson(), id);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
        }
        return new Summary(id, plan.name(), plan.durationSeconds());
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        try {
            if (db.update("DELETE FROM plans WHERE id = ?", id) == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Plan not found");
            }
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Plan is referenced by an experiment", e);
        }
        return ResponseEntity.noContent().build();
    }

    private PortablePlan parse(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Plan exceeds 1 MiB");
        }
        try {
            PortablePlan plan = PortablePlan.parse(new String(bytes, StandardCharsets.UTF_8));
            if (plan.name().length() > 1024) {
                throw new IllegalArgumentException("name must be at most 1024 characters");
            }
            return plan;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid plan: " + e.getMessage());
        } catch (YAMLException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid JSON or YAML");
        }
    }
}
