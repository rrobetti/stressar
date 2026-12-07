package com.bench.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "stressar.credentials.master-key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "spring.datasource.url=jdbc:h2:mem:credentials-test;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class MachineCredentialControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired CredentialVault vault;
    @Autowired ObjectMapper json;

    private UUID machine() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, "node", "old-host", 22, "bench");
        return id;
    }

    private String body(String secret, long targetVersion, long revision) throws Exception {
        return json.writeValueAsString(java.util.Map.of("secret", secret,
                "targetVersion", targetVersion, "expectedRevision", revision));
    }

    @Test
    void encryptsSecretsAndRejectsStaleUpdatesAndDeletes() throws Exception {
        UUID id = machine();
        String path = "/api/machines/" + id + "/credentials";
        String secret = "sample-secret-unique-value";
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123"))
                        .contentType(MediaType.APPLICATION_JSON).content(body(secret, 0, 0)))
                .andExpect(status().isForbidden());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body(secret, 0, 0)))
                .andExpect(status().isNoContent());
        String metadata = mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.keyStatus").value("READY"))
                .andExpect(jsonPath("$.targetVersion").value(0)).andExpect(jsonPath("$.credentialRevision").value(1))
                .andExpect(jsonPath("$.kinds[0]").value("SSH_PASSWORD"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(metadata.contains(secret));
        var stored = db.queryForMap("SELECT nonce, ciphertext FROM machine_credentials WHERE machine_id = ? AND kind = ?", id, "SSH_PASSWORD");
        byte[] nonce = (byte[]) stored.get("NONCE");
        byte[] ciphertext = (byte[]) stored.get("CIPHERTEXT");
        assertFalse(new String(ciphertext, StandardCharsets.ISO_8859_1).contains(secret));
        assertArrayEquals(secret.getBytes(StandardCharsets.UTF_8), vault.open(id, "SSH_PASSWORD", new CredentialVault.Sealed(nonce, ciphertext)));
        assertThrows(GeneralSecurityException.class, () -> vault.open(UUID.randomUUID(), "SSH_PASSWORD", new CredentialVault.Sealed(nonce, ciphertext)));
        assertThrows(GeneralSecurityException.class, () -> vault.open(id, "SUDO_PASSWORD", new CredentialVault.Sealed(nonce, ciphertext)));
        byte[] tampered = ciphertext.clone();
        tampered[0] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> vault.open(id, "SSH_PASSWORD", new CredentialVault.Sealed(nonce, tampered)));
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("replacement", 0, 0)))
                .andExpect(status().isConflict());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("replacement", 0, 1)))
                .andExpect(status().isNoContent());
        assertNotEquals(java.util.Arrays.toString(nonce),
                java.util.Arrays.toString(db.queryForObject("SELECT nonce FROM machine_credentials WHERE machine_id = ?", byte[].class, id)));
        mvc.perform(delete(path + "/SSH_PASSWORD?targetVersion=0&expectedRevision=1")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(delete(path + "/SSH_PASSWORD?targetVersion=0&expectedRevision=2")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("new", 0, 3)))
                .andExpect(status().isNoContent());
        mvc.perform(delete(path + "/SSH_PASSWORD?targetVersion=0&expectedRevision=2")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
    }

    @Test
    void targetChangesRequireExplicitCredentialDeletionAndInvalidateStaleRequests() throws Exception {
        UUID id = machine();
        String path = "/api/machines/" + id + "/credentials";
        mvc.perform(put(path + "/SSH_PRIVATE_KEY").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("private-key-test", 0, 0)))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"node\",\"host\":\"new-host\",\"sshPort\":22,\"sshUsername\":\"bench\"}"))
                .andExpect(status().isConflict());
        mvc.perform(delete(path + "/SSH_PRIVATE_KEY?targetVersion=0&expectedRevision=1")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"node\",\"host\":\"new-host\",\"sshPort\":22,\"sshUsername\":\"bench\"}"))
                .andExpect(status().isOk());
        mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.targetVersion").value(1))
                .andExpect(jsonPath("$.kinds").isEmpty());
        mvc.perform(put(path + "/SSH_PRIVATE_KEY").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("stale", 0, 2)))
                .andExpect(status().isConflict());
        mvc.perform(put(path + "/SUDO_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("new-secret", 1, 2)))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/machines/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM machine_credentials WHERE machine_id = ?", Integer.class, id));
    }

    @Test
    void rejectsMalformedInputsAndWrongVaultKeyWithoutLeakingSecret() throws Exception {
        UUID id = machine();
        String path = "/api/machines/" + id + "/credentials";
        mvc.perform(put(path + "/UNKNOWN").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("secret", 0, 0))).andExpect(status().isBadRequest());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"secret\":\"\",\"targetVersion\":0,\"expectedRevision\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"secret\":\"x\",\"targetVersion\":0,\"expectedRevision\":0,\"unknown\":true}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"secret\":\"\\uD800\",\"targetVersion\":0,\"expectedRevision\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("x".repeat(65537), 0, 0)))
                .andExpect(status().isPayloadTooLarge());
        byte[] original = db.queryForObject("SELECT verifier FROM credential_vault WHERE id = 1", byte[].class);
        try {
            db.update("UPDATE credential_vault SET verifier = ? WHERE id = 1", new byte[32]);
            String result = mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body("sensitive-value", 0, 0)))
                    .andExpect(status().isServiceUnavailable()).andReturn().getResponse().getContentAsString();
            assertFalse(result.contains("sensitive-value"));
            mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.keyStatus").value("MISMATCH"));
            assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM machine_credentials WHERE machine_id = ?", Integer.class, id));
        } finally {
            db.update("UPDATE credential_vault SET verifier = ? WHERE id = 1", original);
        }
    }

    @Test
    void refusesToReinitializeVaultIfVerifierIsMissingButCredentialsRemain() throws Exception {
        UUID id = machine();
        String path = "/api/machines/" + id + "/credentials";
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("saved", 0, 0)))
                .andExpect(status().isNoContent());
        byte[] verifier = db.queryForObject("SELECT verifier FROM credential_vault WHERE id = 1", byte[].class);
        try {
            db.update("UPDATE credential_vault SET verifier = NULL WHERE id = 1");
            mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.keyStatus").value("CORRUPT"));
            mvc.perform(put(path + "/SUDO_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(body("new", 0, 1)))
                    .andExpect(status().isServiceUnavailable());
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM machine_credentials WHERE machine_id = ?", Integer.class, id));
        } finally {
            db.update("UPDATE credential_vault SET verifier = ? WHERE id = 1", verifier);
        }
    }

    @Test
    void concurrentWritesAtSameRevisionCannotOverwriteEachOther() throws Exception {
        UUID id = machine();
        String path = "/api/machines/" + id + "/credentials/SSH_PASSWORD";
        CountDownLatch start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var first = executor.submit(() -> {
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start timed out");
                return mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("first", 0, 0))).andReturn().getResponse().getStatus();
            });
            var second = executor.submit(() -> {
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start timed out");
                return mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body("second", 0, 0))).andReturn().getResponse().getStatus();
            });
            start.countDown();
            assertEquals(java.util.Set.of(204, 409), java.util.Set.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)));
            assertEquals(1L, db.queryForObject("SELECT credential_revision FROM machines WHERE id = ?", Long.class, id));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }
}
