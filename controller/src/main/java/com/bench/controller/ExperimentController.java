package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/experiments")
class ExperimentController {
    private static final int MAX_BYTES = 16384;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Validator validator;

    ExperimentController(JdbcTemplate db, ObjectMapper json, Validator validator) {
        this.db = db;
        this.json = StrictJson.copy(json);
        this.validator = validator;
    }

    record Definition(@NotBlank @Size(max = 120) String name, @Size(max = 4096) String description,
                      @NotNull UUID planId, @NotNull @Size(min = 1, max = 100)
                      List<@NotNull UUID> environmentIds) {}
    record Experiment(UUID id, String name, String description, UUID planId, List<UUID> environmentIds) {}
    record Summary(UUID id, String name, UUID planId, int environmentCount) {}
    record CloneInput(@NotBlank @Size(max = 120) String name) {}
    private record ExperimentRow(UUID id, String name, String description, UUID planId, UUID environmentId) {}

    @GetMapping
    List<Summary> list() {
        return db.query("SELECT e.id, e.name, e.plan_id, COUNT(ee.environment_id) AS environment_count "
                        + "FROM experiments e LEFT JOIN experiment_environments ee ON e.id = ee.experiment_id "
                        + "GROUP BY e.id, e.name, e.plan_id ORDER BY e.name, e.id",
                (rs, row) -> new Summary(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getObject("plan_id", UUID.class), rs.getInt("environment_count")));
    }

    @GetMapping("/{id}")
    Experiment get(@PathVariable UUID id) {
        List<ExperimentRow> rows = db.query("SELECT e.id, e.name, e.description, e.plan_id, ee.environment_id "
                        + "FROM experiments e LEFT JOIN experiment_environments ee ON e.id = ee.experiment_id "
                        + "WHERE e.id = ? ORDER BY ee.position",
                (rs, row) -> new ExperimentRow(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("description"), rs.getObject("plan_id", UUID.class),
                        rs.getObject("environment_id", UUID.class)), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
        ExperimentRow experiment = rows.get(0);
        List<UUID> environments = rows.stream().map(ExperimentRow::environmentId).toList();
        if (environments.contains(null)) throw new IllegalStateException("Stored experiment has no environments");
        return new Experiment(id, experiment.name(), experiment.description(), experiment.planId(), environments);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    ResponseEntity<Experiment> create(HttpServletRequest request) throws IOException {
        Definition definition = parse(request);
        UUID id = UUID.randomUUID();
        try {
            db.update("INSERT INTO experiments (id, name, description, plan_id) VALUES (?, ?, ?, ?)",
                    id, definition.name(), definition.description(), definition.planId());
            insertEnvironments(id, definition.environmentIds());
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A referenced plan or environment is unavailable", e);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(toExperiment(id, definition));
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Experiment update(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        Definition definition = parse(request);
        try {
            List<UUID> plans = db.query("SELECT plan_id FROM experiments WHERE id = ? FOR UPDATE",
                    (rs, row) -> rs.getObject(1, UUID.class), id);
            if (plans.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
            if (!plans.get(0).equals(definition.planId())) {
                Integer bindingCount = db.queryForObject("SELECT COUNT(*) FROM experiment_sql_bindings WHERE experiment_id = ?",
                        Integer.class, id);
                if (bindingCount != null && bindingCount > 0)
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Clear SQL bindings before changing plans");
            }
            int rows = db.update("UPDATE experiments SET name = ?, description = ?, plan_id = ? WHERE id = ?",
                    definition.name(), definition.description(), definition.planId(), id);
            if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
            db.update("DELETE FROM experiment_environments WHERE experiment_id = ?", id);
            insertEnvironments(id, definition.environmentIds());
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A referenced plan or environment is unavailable", e);
        }
        return toExperiment(id, definition);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (db.update("DELETE FROM experiments WHERE id = ?", id) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/{id}/clone", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    ResponseEntity<Experiment> cloneExperiment(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(4097);
        if (body.length > 4096) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Clone request exceeds 4 KiB");
        CloneInput input;
        try {
            input = json.readValue(body, CloneInput.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid clone request", e);
        }
        if (input == null || !validator.validate(input).isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Clone name must contain 1-120 characters");
        List<UUID> rows = db.query("SELECT id FROM experiments WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getObject(1, UUID.class), id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Experiment not found");
        UUID copy = UUID.randomUUID();
        db.update("INSERT INTO experiments (id, name, description, plan_id) "
                + "SELECT ?, ?, description, plan_id FROM experiments WHERE id = ?", copy, input.name(), id);
        db.update("INSERT INTO experiment_environments (experiment_id, environment_id, position) "
                + "SELECT ?, environment_id, position FROM experiment_environments WHERE experiment_id = ?", copy, id);
        db.update("INSERT INTO experiment_sql_bindings (experiment_id, query_group, sql_workload_id) "
                + "SELECT ?, query_group, sql_workload_id FROM experiment_sql_bindings WHERE experiment_id = ?", copy, id);
        return ResponseEntity.status(HttpStatus.CREATED).body(get(copy));
    }

    private Definition parse(HttpServletRequest request) throws IOException {
        byte[] body = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (body.length > MAX_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Experiment exceeds 16 KiB");
        Definition definition;
        try {
            definition = json.readValue(body, Definition.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid experiment JSON or unsupported field", e);
        }
        if (definition == null || !validator.validate(definition).isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid experiment definition");
        if (new HashSet<>(definition.environmentIds()).size() != definition.environmentIds().size())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate environment");
        return definition;
    }

    private void insertEnvironments(UUID id, List<UUID> environments) {
        for (int i = 0; i < environments.size(); i++)
            db.update("INSERT INTO experiment_environments (experiment_id, environment_id, position) VALUES (?, ?, ?)",
                    id, environments.get(i), i);
    }

    private Experiment toExperiment(UUID id, Definition definition) {
        return new Experiment(id, definition.name(), definition.description(), definition.planId(),
                List.copyOf(definition.environmentIds()));
    }
}
