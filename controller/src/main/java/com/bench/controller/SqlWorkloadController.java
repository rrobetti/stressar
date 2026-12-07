package com.bench.controller;

import com.bench.plan.PortableSqlWorkload;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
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
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/sql-workloads")
class SqlWorkloadController {
    private final JdbcTemplate db;
    private final ObjectMapper json;

    SqlWorkloadController(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Summary(UUID id, String name, int statementCount) {}

    @GetMapping
    List<Summary> list() {
        return db.query("SELECT id, name, statement_count FROM sql_workloads ORDER BY name, id",
                (rs, row) -> new Summary(rs.getObject("id", UUID.class), rs.getString("name"), rs.getInt("statement_count")));
    }

    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    JsonNode get(@PathVariable UUID id) throws IOException {
        return json.readTree(document(id));
    }

    @GetMapping(value = "/{id}/yaml", produces = "application/yaml")
    String getYaml(@PathVariable UUID id) {
        return PortableSqlWorkload.parse(document(id)).toYaml();
    }

    @PostMapping("/validate")
    JsonNode validate(HttpServletRequest request) throws IOException {
        return json.readTree(parse(request).toJson());
    }

    @PostMapping
    ResponseEntity<Summary> create(HttpServletRequest request) throws IOException {
        PortableSqlWorkload definition = parse(request);
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO sql_workloads (id, name, statement_count, document) VALUES (?, ?, ?, ?)",
                id, definition.name(), definition.statementCount(), definition.toJson());
        return ResponseEntity.status(HttpStatus.CREATED).body(summary(id, definition));
    }

    @PutMapping("/{id}")
    Summary update(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        PortableSqlWorkload definition = parse(request);
        int rows = db.update("UPDATE sql_workloads SET name = ?, statement_count = ?, document = ? WHERE id = ?",
                definition.name(), definition.statementCount(), definition.toJson(), id);
        if (rows == 0) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SQL workload not found");
        return summary(id, definition);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        try {
            if (db.update("DELETE FROM sql_workloads WHERE id = ?", id) == 0)
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SQL workload not found");
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "SQL workload is referenced by an experiment", e);
        }
        return ResponseEntity.noContent().build();
    }

    private String document(UUID id) {
        List<String> documents = db.query("SELECT document FROM sql_workloads WHERE id = ?", (rs, row) -> rs.getString(1), id);
        if (documents.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "SQL workload not found");
        return documents.get(0);
    }

    private PortableSqlWorkload parse(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(PortableSqlWorkload.MAX_BYTES + 1);
        if (bytes.length > PortableSqlWorkload.MAX_BYTES)
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "SQL workload exceeds 1 MiB");
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            return PortableSqlWorkload.parse(text);
        } catch (CharacterCodingException | YAMLException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SQL workload JSON or YAML", e);
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SQL workload: " + e.getMessage(), e);
        }
    }

    private Summary summary(UUID id, PortableSqlWorkload definition) {
        return new Summary(id, definition.name(), definition.statementCount());
    }
}
