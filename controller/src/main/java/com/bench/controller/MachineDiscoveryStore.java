package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
class MachineDiscoveryStore {
    private static final TypeReference<Map<String, String>> DETAILS_TYPE = new TypeReference<>() {};
    private final JdbcTemplate db;
    private final ObjectMapper json;

    MachineDiscoveryStore(JdbcTemplate db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    record Discovery(Instant capturedAt, Map<String, String> details) {}

    @Transactional
    void save(MachineController.Machine target, Map<String, String> details) {
        List<Long> versions = db.query("SELECT target_version FROM machines WHERE id = ? FOR UPDATE",
                (rs, row) -> rs.getLong(1), target.id());
        if (versions.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        if (versions.get(0) != target.targetVersion()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Machine SSH target changed during discovery");
        }
        try {
            db.update("MERGE INTO machine_discoveries (machine_id, captured_at, details) KEY(machine_id) VALUES (?, ?, ?)",
                    target.id(), Instant.now().toString(), json.writeValueAsString(details));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize discovery", e);
        }
    }

    Discovery find(UUID id) {
        List<Discovery> matches = db.query("SELECT captured_at, details FROM machine_discoveries WHERE machine_id = ?",
                (rs, row) -> {
                    try {
                        return new Discovery(Instant.parse(rs.getString("captured_at")),
                                json.readValue(rs.getString("details"), DETAILS_TYPE));
                    } catch (JsonProcessingException | java.time.format.DateTimeParseException e) {
                        throw new SQLException("Invalid stored discovery", e);
                    }
                }, id);
        if (matches.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "No saved discovery");
        return matches.get(0);
    }
}
