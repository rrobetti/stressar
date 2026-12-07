package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/experiments/{id}/sql-bindings")
class ExperimentSqlBindingController {
    private static final int MAX_BYTES = 131072;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Validator validator;

    ExperimentSqlBindingController(JdbcTemplate db, ObjectMapper json, Validator validator) {
        this.db = db;
        this.json = StrictJson.copy(json);
        this.validator = validator;
    }

    record Binding(@NotBlank @Size(max = 1024) String queryGroup, @NotNull UUID sqlWorkloadId) {}
    record Bindings(@NotNull UUID planId, @NotNull @Min(0) Long version,
                    @NotNull @Size(max = 100) List<@NotNull @Valid Binding> bindings) {}
    private record Row(UUID planId, long version, String queryGroup, UUID sqlWorkloadId) {}

    @GetMapping
    Bindings get(@PathVariable UUID id) {
        List<Row> rows = db.query("SELECT e.plan_id, e.sql_bindings_version, b.query_group, b.sql_workload_id FROM experiments e "
                        + "LEFT JOIN experiment_sql_bindings b ON b.experiment_id = e.id "
                        + "WHERE e.id = ? ORDER BY b.query_group",
                (rs, row) -> new Row(rs.getObject("plan_id", UUID.class), rs.getLong("sql_bindings_version"),
                        rs.getString("query_group"),
                        rs.getObject("sql_workload_id", UUID.class)), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
        List<Binding> bindings = new ArrayList<>();
        for (Row row : rows) {
            if (row.queryGroup() != null) bindings.add(new Binding(row.queryGroup(), row.sqlWorkloadId()));
        }
        return new Bindings(rows.get(0).planId(), rows.get(0).version(), bindings);
    }

    @PutMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Bindings replace(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        Bindings input = parse(request);
        List<Row> plans = db.query("SELECT plan_id, sql_bindings_version FROM experiments WHERE id = ? FOR UPDATE",
                (rs, row) -> new Row(rs.getObject(1, UUID.class), rs.getLong(2), null, null), id);
        if (plans.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
        if (!plans.get(0).planId().equals(input.planId()) || plans.get(0).version() != input.version())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SQL bindings or plan changed; reload before saving");
        String plan = db.queryForObject("SELECT document FROM plans WHERE id = ? FOR UPDATE", String.class, input.planId());
        if (plan == null) throw new IllegalStateException("Stored plan has no document");
        JsonNode distribution = json.readTree(plan).path("workload").path("distribution");
        if (!distribution.isArray()) throw new IllegalStateException("Stored plan has no workload distribution");
        Set<String> groups = new HashSet<>();
        for (JsonNode group : distribution) {
            if (!group.path("queryGroup").isTextual())
                throw new IllegalStateException("Stored plan has invalid workload group");
            groups.add(group.path("queryGroup").asText());
        }
        Set<String> used = new HashSet<>();
        for (Binding binding : input.bindings()) {
            if (!used.add(binding.queryGroup()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate workload group binding");
            if (!groups.contains(binding.queryGroup()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Binding references a group absent from the plan");
        }
        try {
            db.update("DELETE FROM experiment_sql_bindings WHERE experiment_id = ?", id);
            for (Binding binding : input.bindings()) {
                db.update("INSERT INTO experiment_sql_bindings (experiment_id, query_group, sql_workload_id) VALUES (?, ?, ?)",
                        id, binding.queryGroup(), binding.sqlWorkloadId());
            }
            db.update("UPDATE experiments SET sql_bindings_version = ? WHERE id = ?",
                    Math.addExact(input.version(), 1), id);
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A referenced SQL workload is unavailable", e);
        }
        return get(id);
    }

    private Bindings parse(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "SQL bindings exceed 128 KiB");
        Bindings bindings;
        try {
            bindings = json.readValue(body, Bindings.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SQL binding JSON or unsupported field", e);
        }
        if (bindings == null || !validator.validate(bindings).isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SQL bindings");
        return bindings;
    }
}
