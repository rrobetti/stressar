package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "stressar.credentials.master-key=",
        "spring.datasource.url=jdbc:h2:mem:credentials-no-key;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class MachineCredentialNoKeyTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;

    @Test
    void missingOrInvalidKeysNeverStorePlaintext() throws Exception {
        assertThrows(IllegalStateException.class, () -> new CredentialVault("not-base64"));
        assertThrows(IllegalStateException.class, () -> new CredentialVault("YWJj"));
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, "node", "host", 22, "bench");
        String path = "/api/machines/" + id + "/credentials";
        mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.keyStatus").value("NOT_CONFIGURED"));
        mvc.perform(put(path + "/SSH_PASSWORD").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"secret\":\"not-stored\",\"targetVersion\":0,\"expectedRevision\":0}"))
                .andExpect(status().isServiceUnavailable());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM machine_credentials", Integer.class));
    }
}
