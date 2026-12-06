package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.sql.SQLException;

@RestController
@RequestMapping("/api/machines")
class MachineController {
    private static final Logger logger = LoggerFactory.getLogger(MachineController.class);
    static final String HOST_PATTERN = "[A-Za-z0-9.:-]+";
    static final String USER_PATTERN = "[A-Za-z_][A-Za-z0-9_.-]*";
    static final String TAG_PATTERN = "[A-Za-z0-9][A-Za-z0-9_.-]*";
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final String FIELDS = "id, name, host, ssh_port, ssh_username, labels, machine_groups, target_version";
    private final JdbcTemplate db;
    private final SshConnectivityTester ssh;
    private final MachineDiscoveryStore discoveries;
    private final ObjectMapper json;

    MachineController(JdbcTemplate db, SshConnectivityTester ssh, MachineDiscoveryStore discoveries, ObjectMapper json) {
        this.db = db;
        this.ssh = ssh;
        this.discoveries = discoveries;
        this.json = json;
    }

    record MachineInput(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 253) @Pattern(regexp = HOST_PATTERN) String host,
            @Min(1) @Max(65535) int sshPort,
            @NotBlank @Size(max = 64) @Pattern(regexp = USER_PATTERN) String sshUsername,
            @Size(max = 32) List<@NotBlank @Size(max = 64) @Pattern(regexp = TAG_PATTERN) String> labels,
            @Size(max = 32) List<@NotBlank @Size(max = 64) @Pattern(regexp = TAG_PATTERN) String> groups) {}

    record Machine(UUID id, String name, String host, int sshPort, String sshUsername,
                   List<String> labels, List<String> groups, @JsonIgnore long targetVersion) {}
    record ConnectivityResult(String status) {}
    record PrivilegeResult(MachinePrivileges.Status status, String host, int sshPort, String sshUsername) {}

    @GetMapping
    List<Machine> list() {
        return db.query("SELECT " + FIELDS + " FROM machines ORDER BY name, id", machineMapper());
    }

    @PostMapping
    ResponseEntity<Machine> create(@Valid @RequestBody MachineInput input) {
        UUID id = UUID.randomUUID();
        List<String> labels = input.labels() == null ? List.of() : input.labels();
        List<String> groups = input.groups() == null ? List.of() : input.groups();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username, labels, machine_groups) VALUES (?, ?, ?, ?, ?, ?, ?)",
                id, input.name(), input.host(), input.sshPort(), input.sshUsername(), encode(labels), encode(groups));
        return ResponseEntity.status(HttpStatus.CREATED).body(machine(id, input, labels, groups));
    }

    @PostMapping("/{id}/connectivity")
    ConnectivityResult testConnectivity(@PathVariable UUID id) {
        Machine target = find(id);
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        try {
            ssh.test(target);
            logger.info("SSH connectivity check actor={} machine={} outcome=connected", actor, id);
        } catch (ResponseStatusException e) {
            logger.warn("SSH connectivity check actor={} machine={} status={}", actor, id, e.getStatusCode());
            throw e;
        }
        return new ConnectivityResult("CONNECTED");
    }

    @PostMapping("/{id}/discovery")
    Map<String, String> discover(@PathVariable UUID id) {
        Machine target = find(id);
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        try {
            Map<String, String> result = ssh.discover(target);
            discoveries.save(target, result);
            logger.info("SSH discovery actor={} machine={} outcome=completed", actor, id);
            return result;
        } catch (ResponseStatusException e) {
            logger.warn("SSH discovery actor={} machine={} status={}", actor, id, e.getStatusCode());
            throw e;
        }
    }

    @PostMapping("/{id}/privileges")
    PrivilegeResult checkPrivileges(@PathVariable UUID id) {
        Machine target = find(id);
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        try {
            MachinePrivileges.Status status = ssh.checkPrivileges(target);
            if (find(id).targetVersion() != target.targetVersion()) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Machine SSH target changed during privilege check");
            }
            logger.info("SSH privilege check actor={} machine={} outcome={}", actor, id, status);
            return new PrivilegeResult(status, target.host(), target.sshPort(), target.sshUsername());
        } catch (ResponseStatusException e) {
            logger.warn("SSH privilege check actor={} machine={} status={}", actor, id, e.getStatusCode());
            throw e;
        }
    }

    @GetMapping("/{id}/discovery")
    MachineDiscoveryStore.Discovery savedDiscovery(@PathVariable UUID id) {
        find(id);
        return discoveries.find(id);
    }

    @PutMapping("/{id}")
    @Transactional
    Machine update(@PathVariable UUID id, @Valid @RequestBody MachineInput input) {
        List<Machine> matches = db.query("SELECT " + FIELDS + " FROM machines WHERE id = ? FOR UPDATE", machineMapper(), id);
        if (matches.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        Machine previous = matches.get(0);
        boolean targetChanged = !previous.host().equals(input.host()) || previous.sshPort() != input.sshPort()
                || !previous.sshUsername().equals(input.sshUsername());
        if (targetChanged && db.queryForObject("SELECT COUNT(*) FROM machine_reservations WHERE machine_id = ?",
                Integer.class, id) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Release the reservation before changing the SSH target");
        }
        if (targetChanged && db.queryForObject("SELECT COUNT(*) FROM machine_credentials WHERE machine_id = ?",
                Integer.class, id) > 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Delete stored credentials before changing the SSH target");
        }
        int rows = db.update("UPDATE machines SET name = ?, host = ?, ssh_port = ?, ssh_username = ?, "
                        + "labels = COALESCE(?, labels), machine_groups = COALESCE(?, machine_groups), "
                        + "target_version = target_version + ? WHERE id = ?",
                input.name(), input.host(), input.sshPort(), input.sshUsername(),
                input.labels() == null ? null : encode(input.labels()),
                input.groups() == null ? null : encode(input.groups()), targetChanged ? 1 : 0, id);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        }
        if (targetChanged) db.update("DELETE FROM machine_discoveries WHERE machine_id = ?", id);
        return find(id);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        try {
            if (db.update("DELETE FROM machines WHERE id = ?", id) == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
            }
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Machine is assigned to an environment or reserved", e);
        }
        return ResponseEntity.noContent().build();
    }

    Machine find(UUID id) {
        List<Machine> matches = db.query("SELECT " + FIELDS + " FROM machines WHERE id = ?", machineMapper(), id);
        if (matches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        }
        return matches.get(0);
    }

    private RowMapper<Machine> machineMapper() {
        return (rs, row) -> {
            try {
                return new Machine(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("host"),
                        rs.getInt("ssh_port"), rs.getString("ssh_username"),
                        json.readValue(rs.getString("labels"), STRING_LIST),
                        json.readValue(rs.getString("machine_groups"), STRING_LIST), rs.getLong("target_version"));
            } catch (JsonProcessingException e) {
                throw new SQLException("Invalid stored machine metadata", e);
            }
        };
    }

    private String encode(List<String> value) {
        try {
            return json.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot serialize machine metadata", e);
        }
    }

    private Machine machine(UUID id, MachineInput input, List<String> labels, List<String> groups) {
        return new Machine(id, input.name(), input.host(), input.sshPort(), input.sshUsername(), labels, groups, 0);
    }
}
