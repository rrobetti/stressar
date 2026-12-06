package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@RestController
@RequestMapping("/api/machines/{machineId}/credentials")
class MachineCredentialController {
    private static final Logger logger = LoggerFactory.getLogger(MachineCredentialController.class);
    private static final Set<String> KINDS = Set.of("SSH_PASSWORD", "SSH_PRIVATE_KEY", "SSH_KEY_PASSPHRASE", "SUDO_PASSWORD");
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final CredentialVault vault;

    MachineCredentialController(JdbcTemplate db, ObjectMapper json, CredentialVault vault) {
        this.db = db;
        this.json = StrictJson.copy(json);
        this.vault = vault;
    }

    static final class SecretInput {
        public String secret;
        public Long targetVersion;
        public Long expectedRevision;
    }
    private record Versions(String host, int sshPort, String sshUsername, long targetVersion, long credentialRevision) {}
    record Status(String keyStatus, String host, int sshPort, String sshUsername,
                  long targetVersion, long credentialRevision, List<String> kinds) {}

    @GetMapping
    Status status(@PathVariable UUID machineId) {
        Versions versions = requireMachine(machineId, false);
        byte[] verifier = db.queryForObject("SELECT verifier FROM credential_vault WHERE id = 1", byte[].class);
        String keyStatus = verifier == null && hasStoredCredentials() ? "CORRUPT"
                : !vault.available() ? "NOT_CONFIGURED"
                : verifier == null || MessageDigest.isEqual(verifier, vault.verifier()) ? "READY" : "MISMATCH";
        List<String> kinds = db.query("SELECT kind FROM machine_credentials WHERE machine_id = ? ORDER BY kind",
                (rs, row) -> rs.getString(1), machineId);
        return new Status(keyStatus, versions.host(), versions.sshPort(), versions.sshUsername(),
                versions.targetVersion(), versions.credentialRevision(), kinds);
    }

    @PutMapping(value = "/{kind}", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Transactional
    ResponseEntity<Void> put(@PathVariable UUID machineId, @PathVariable String kind, HttpServletRequest request) throws IOException {
        requireKind(kind);
        byte[] body = request.getInputStream().readNBytes(393217);
        byte[] plaintext = null;
        try {
            if (body.length > 393216)
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Credential request exceeds 384 KiB");
            SecretInput input;
            try {
                input = json.readValue(body, SecretInput.class);
            } catch (JsonProcessingException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid credential JSON");
            }
            if (input == null || input.secret == null || input.secret.isEmpty() || input.targetVersion == null
                    || input.expectedRevision == null || input.targetVersion < 0 || input.expectedRevision < 0)
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credential and current versions are required");
            try {
                ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder()
                        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                        .encode(CharBuffer.wrap(input.secret));
                plaintext = new byte[encoded.remaining()];
                encoded.get(plaintext);
                if (encoded.hasArray()) Arrays.fill(encoded.array(), (byte) 0);
                input.secret = null;
            } catch (CharacterCodingException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Credential contains invalid text");
            }
            if (plaintext.length > 65536)
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Credential exceeds 64 KiB");
            Versions versions = requireMachine(machineId, true);
            requireVersions(versions, input.targetVersion, input.expectedRevision);
            if (!vault.available())
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Credential master key is not configured");
            byte[] stored = db.queryForObject("SELECT verifier FROM credential_vault WHERE id = 1 FOR UPDATE", byte[].class);
            byte[] verifier = vault.verifier();
            if (stored == null && hasStoredCredentials())
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Credential vault verifier is missing");
            if (stored != null && !MessageDigest.isEqual(stored, verifier))
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Credential master key does not match the vault");
            CredentialVault.Sealed sealed = vault.seal(machineId, kind, plaintext);
            if (stored == null) db.update("UPDATE credential_vault SET verifier = ? WHERE id = 1", verifier);
            db.update("MERGE INTO machine_credentials (machine_id, kind, nonce, ciphertext) KEY(machine_id, kind) VALUES (?, ?, ?, ?)",
                    machineId, kind, sealed.nonce(), sealed.ciphertext());
            advanceRevision(machineId, versions);
            audit(machineId, kind, "store-requested");
            return ResponseEntity.noContent().build();
        } finally {
            Arrays.fill(body, (byte) 0);
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }

    @DeleteMapping("/{kind}")
    @Transactional
    ResponseEntity<Void> delete(@PathVariable UUID machineId, @PathVariable String kind,
                                @RequestParam long targetVersion, @RequestParam long expectedRevision) {
        requireKind(kind);
        if (targetVersion < 0 || expectedRevision < 0)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid version");
        Versions versions = requireMachine(machineId, true);
        requireVersions(versions, targetVersion, expectedRevision);
        if (db.update("DELETE FROM machine_credentials WHERE machine_id = ? AND kind = ?", machineId, kind) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Credential not found");
        advanceRevision(machineId, versions);
        audit(machineId, kind, "delete-requested");
        return ResponseEntity.noContent().build();
    }

    private Versions requireMachine(UUID machineId, boolean lock) {
        List<Versions> machines = db.query("SELECT host, ssh_port, ssh_username, target_version, credential_revision "
                        + "FROM machines WHERE id = ?" + (lock ? " FOR UPDATE" : ""),
                (rs, row) -> new Versions(rs.getString(1), rs.getInt(2), rs.getString(3), rs.getLong(4), rs.getLong(5)), machineId);
        if (machines.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Machine not found");
        return machines.get(0);
    }

    private void requireVersions(Versions current, long targetVersion, long expectedRevision) {
        if (current.targetVersion() != targetVersion || current.credentialRevision() != expectedRevision)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Machine target or credentials changed; reload credentials");
    }

    private void advanceRevision(UUID machineId, Versions current) {
        if (current.credentialRevision() == Long.MAX_VALUE)
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Credential revision is exhausted");
        db.update("UPDATE machines SET credential_revision = ? WHERE id = ?", current.credentialRevision() + 1, machineId);
    }

    private void requireKind(String kind) {
        if (!KINDS.contains(kind)) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Unknown credential kind");
    }

    private boolean hasStoredCredentials() {
        return Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM machine_credentials)", Boolean.class));
    }

    private void audit(UUID machineId, String kind, String action) {
        String actor = SecurityContextHolder.getContext().getAuthentication().getName();
        logger.info("Credential actor={} machine={} kind={} action={}", actor, machineId, kind, action);
    }
}
