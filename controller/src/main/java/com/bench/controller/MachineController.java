package com.bench.controller;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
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
import java.util.UUID;

@RestController
@RequestMapping("/api/machines")
class MachineController {
    private static final Logger logger = LoggerFactory.getLogger(MachineController.class);
    static final String HOST_PATTERN = "[A-Za-z0-9.:-]+";
    static final String USER_PATTERN = "[A-Za-z_][A-Za-z0-9_.-]*";
    private final JdbcTemplate db;
    private final SshConnectivityTester ssh;

    MachineController(JdbcTemplate db, SshConnectivityTester ssh) {
        this.db = db;
        this.ssh = ssh;
    }

    record MachineInput(
            @NotBlank @Size(max = 120) String name,
            @NotBlank @Size(max = 253) @Pattern(regexp = HOST_PATTERN) String host,
            @Min(1) @Max(65535) int sshPort,
            @NotBlank @Size(max = 64) @Pattern(regexp = USER_PATTERN) String sshUsername) {}

    record Machine(UUID id, String name, String host, int sshPort, String sshUsername) {}
    record ConnectivityResult(String status) {}

    @GetMapping
    List<Machine> list() {
        return db.query("SELECT id, name, host, ssh_port, ssh_username FROM machines ORDER BY name, id",
                (rs, row) -> new Machine(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("host"), rs.getInt("ssh_port"), rs.getString("ssh_username")));
    }

    @PostMapping
    ResponseEntity<Machine> create(@Valid @RequestBody MachineInput input) {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, input.name(), input.host(), input.sshPort(), input.sshUsername());
        return ResponseEntity.status(HttpStatus.CREATED).body(machine(id, input));
    }

    @PostMapping("/{id}/connectivity")
    ConnectivityResult testConnectivity(@PathVariable UUID id) {
        List<Machine> matches = db.query(
                "SELECT id, name, host, ssh_port, ssh_username FROM machines WHERE id = ?",
                (rs, row) -> new Machine(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("host"), rs.getInt("ssh_port"), rs.getString("ssh_username")), id);
        if (matches.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        }
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        try {
            ssh.test(matches.get(0));
            logger.info("SSH connectivity check actor={} machine={} outcome=connected", actor, id);
        } catch (ResponseStatusException e) {
            logger.warn("SSH connectivity check actor={} machine={} status={}", actor, id, e.getStatusCode());
            throw e;
        }
        return new ConnectivityResult("CONNECTED");
    }

    @PutMapping("/{id}")
    Machine update(@PathVariable UUID id, @Valid @RequestBody MachineInput input) {
        int rows = db.update("UPDATE machines SET name = ?, host = ?, ssh_port = ?, ssh_username = ? WHERE id = ?",
                input.name(), input.host(), input.sshPort(), input.sshUsername(), id);
        if (rows == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        }
        return machine(id, input);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (db.update("DELETE FROM machines WHERE id = ?", id) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        }
        return ResponseEntity.noContent().build();
    }

    private Machine machine(UUID id, MachineInput input) {
        return new Machine(id, input.name(), input.host(), input.sshPort(), input.sshUsername());
    }
}
