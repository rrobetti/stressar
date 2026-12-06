package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/environments")
class EnvironmentController {
    private static final int MAX_BYTES = 1_048_576;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Validator validator;
    private final ComponentCatalog catalog;

    EnvironmentController(JdbcTemplate db, ObjectMapper json, Validator validator, ComponentCatalog catalog) {
        this.db = db;
        this.json = json.copy()
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
        this.validator = validator;
        this.catalog = catalog;
    }

    record Assignment(
            @NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String id,
            @NotBlank @Size(max = 80) @Pattern(regexp = "[a-z0-9]+(?:-[a-z0-9]+)*") String type,
            @NotNull UUID machineId,
            @Size(max = 80) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._+:-]*") String version) {}

    record Link(
            @NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String from,
            @NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String to) {}

    record Definition(
            @Min(1) @Max(1) int schemaVersion,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 4096) String description,
            @NotNull @Size(max = 100) List<@NotNull @Valid Assignment> components,
            @NotNull @Size(max = 500) List<@NotNull @Valid Link> links) {}

    record Summary(UUID id, String name, int componentCount) {}

    @GetMapping
    List<Summary> list() {
        return db.query("SELECT id, name, component_count FROM environments ORDER BY name, id",
                (rs, row) -> new Summary(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("component_count")));
    }

    @GetMapping("/{id}")
    Definition get(@PathVariable UUID id) {
        List<String> documents = db.query("SELECT document FROM environments WHERE id = ?",
                (rs, row) -> rs.getString(1), id);
        if (documents.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Environment not found");
        try {
            return json.readValue(documents.get(0), Definition.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Invalid stored environment", e);
        }
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    ResponseEntity<Summary> create(HttpServletRequest request) throws IOException {
        return createDefinition(parseAndValidate(request));
    }

    @Transactional
    ResponseEntity<Summary> createDefinition(Definition definition) throws JsonProcessingException {
        validateDefinition(definition);
        UUID id = UUID.randomUUID();
        try {
            db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                    id, definition.name(), definition.components().size(), json.writeValueAsString(definition));
            insertMachines(id, definition);
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A referenced machine is no longer available", e);
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(summary(id, definition));
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    Summary update(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        Definition definition = parseAndValidate(request);
        try {
            int rows = db.update("UPDATE environments SET name = ?, component_count = ?, document = ? WHERE id = ?",
                    definition.name(), definition.components().size(), json.writeValueAsString(definition), id);
            if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Environment not found");
            db.update("DELETE FROM environment_machines WHERE environment_id = ?", id);
            insertMachines(id, definition);
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "A referenced machine is no longer available", e);
        }
        return summary(id, definition);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (db.update("DELETE FROM environments WHERE id = ?", id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Environment not found");
        }
        return ResponseEntity.noContent().build();
    }

    private Definition parseAndValidate(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Environment exceeds 1 MiB");
        Definition value;
        try {
            value = json.readValue(bytes, Definition.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid environment JSON or unsupported field", e);
        }
        if (value == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Environment must be an object");
        validateDefinition(value);
        return value;
    }

    void validateDefinition(Definition value) {
        var violations = validator.validate(value);
        if (!violations.isEmpty()) {
            String message = violations.stream().map(v -> v.getPropertyPath() + ": " + v.getMessage())
                    .sorted().collect(Collectors.joining("; "));
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
        }
        Set<String> validTypes = catalog.list().stream().map(component -> component.id()).collect(Collectors.toSet());
        Set<String> ids = new HashSet<>();
        for (Assignment component : value.components()) {
            if (!ids.add(component.id())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate component ID: " + component.id());
            if (!validTypes.contains(component.type())) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown component type: " + component.type());
        }
        Set<Link> links = new HashSet<>();
        for (Link link : value.links()) {
            if (!ids.contains(link.from()) || !ids.contains(link.to()) || link.from().equals(link.to()) || !links.add(link)) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid or duplicate component link");
            }
        }
    }

    private void insertMachines(UUID id, Definition value) {
        Set<UUID> machines = value.components().stream().map(Assignment::machineId).collect(Collectors.toSet());
        for (UUID machine : machines) {
            db.update("INSERT INTO environment_machines (environment_id, machine_id) VALUES (?, ?)", id, machine);
        }
    }

    private Summary summary(UUID id, Definition value) {
        return new Summary(id, value.name(), value.components().size());
    }
}
