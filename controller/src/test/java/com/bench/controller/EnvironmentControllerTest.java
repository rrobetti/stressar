package com.bench.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "spring.datasource.url=jdbc:h2:mem:environments;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class EnvironmentControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private UUID machine() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, "node", "localhost", 22, "bench");
        return id;
    }

    private String document(UUID machine) {
        return """
                {"schemaVersion":1,"name":"test","description":"topology",
                 "components":[{"id":"db","type":"postgresql","machineId":"%s","version":"16"},
                               {"id":"load","type":"stressar","machineId":"%s"}],
                 "links":[{"from":"load","to":"db"}]}
                """.formatted(machine, machine);
    }

    private String create(String body) throws Exception {
        String response = mvc.perform(post("/api/environments").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asText();
    }

    @Test
    void managesDefinitionsAndProtectsAssignedMachines() throws Exception {
        UUID first = machine();
        UUID second = machine();
        String id = create(document(first));
        mvc.perform(get("/api/environments").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].componentCount").value(2));
        mvc.perform(get("/api/environments/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.links[0].from").value("load"))
                .andExpect(jsonPath("$.components[0].machineId").value(first.toString()));
        mvc.perform(delete("/api/machines/" + first).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/environments/" + id).with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(document(second)))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/machines/" + first).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/machines/" + second).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/environments/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/machines/" + second).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/environments/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsInvalidInputAndRollsBackMissingMachineUpdates() throws Exception {
        UUID machine = machine();
        String valid = document(machine);
        String id = create(valid);
        for (String invalid : new String[] {
                valid.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                valid.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
                valid.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
                valid.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                valid + "{}",
                valid.replace("\"type\":\"postgresql\"", "\"type\":\"unknown\""),
                valid.replace("\"id\":\"load\"", "\"id\":\"db\""),
                valid.replace("\"to\":\"db\"", "\"to\":\"missing\""),
                valid.replace("\"to\":\"db\"", "\"to\":\"load\""),
                valid.replace("{\"from\":\"load\",\"to\":\"db\"}", "{\"from\":\"load\",\"to\":\"db\"},{\"from\":\"load\",\"to\":\"db\"}"),
                valid.replace("\"links\":[", "\"links\":[null,"),
                valid.replace("\"name\":\"test\"", "\"password\":\"secret\",\"name\":\"test\""),
                valid.replace("\"version\":\"16\"", "\"version\":\"16\",\"password\":\"secret\"")
        }) {
            mvc.perform(post("/api/environments").with(httpBasic("admin", "test-password-123"))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/environments").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(" ".repeat(1_048_577)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(put("/api/environments/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(valid.replace(machine.toString(), UUID.randomUUID().toString())))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/environments/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(jsonPath("$.components[0].machineId").value(machine.toString()));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM environment_machines WHERE environment_id = ? AND machine_id = ?",
                Integer.class, UUID.fromString(id), machine));
    }

    @Test
    void requiresAuthenticationAndCsrf() throws Exception {
        mvc.perform(get("/api/environments")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/environments").with(httpBasic("admin", "test-password-123"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }
}
