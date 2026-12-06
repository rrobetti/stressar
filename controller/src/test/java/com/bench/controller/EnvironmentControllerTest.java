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
import static org.junit.jupiter.api.Assertions.assertFalse;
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
                valid.replace("\"name\":\"test\"", "\"name\":123"),
                valid.replace("\"version\":\"16\"", "\"version\":16"),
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

    @Test
    void exportsPortableJsonAndYamlAndImportsWithExplicitRemapping() throws Exception {
        UUID source = machine();
        UUID destination = machine();
        String id = create(document(source));
        String exported = mvc.perform(get("/api/environments/" + id + "/portable")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.machineRoles[0]").value("machine-1"))
                .andExpect(jsonPath("$.components[0].machineRole").value("machine-1"))
                .andExpect(jsonPath("$.components[1].machineRole").value("machine-1"))
                .andReturn().getResponse().getContentAsString();
        assertFalse(exported.contains(source.toString()));
        assertFalse(exported.contains("machineId"));
        String yaml = mvc.perform(get("/api/environments/" + id + "/portable.yaml")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertFalse(yaml.contains(source.toString()));
        String validated = mvc.perform(post("/api/environments/portable/validate")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType("application/yaml").content(yaml))
                .andExpect(status().isOk()).andExpect(jsonPath("$.links[0].to").value("db"))
                .andReturn().getResponse().getContentAsString();
        String importBody = "{\"document\":" + validated + ",\"machines\":{\"machine-1\":\"" + destination + "\"}}";
        String imported = mvc.perform(post("/api/environments/portable/import")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(importBody))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String newId = json.readTree(imported).get("id").asText();
        mvc.perform(get("/api/environments/" + newId).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.components[0].machineId").value(destination.toString()))
                .andExpect(jsonPath("$.components[1].machineId").value(destination.toString()));
        Integer before = db.queryForObject("SELECT COUNT(*) FROM environments", Integer.class);
        mvc.perform(post("/api/environments/portable/import")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(importBody.replace(destination.toString(), UUID.randomUUID().toString())))
                .andExpect(status().isConflict());
        assertEquals(before, db.queryForObject("SELECT COUNT(*) FROM environments", Integer.class));
    }

    @Test
    void rejectsUnsafePortableDataAndIncompleteMappings() throws Exception {
        UUID first = machine();
        UUID second = machine();
        String source = document(first).replaceFirst("\"id\":\"load\",\"type\":\"stressar\",\"machineId\":\"" + first,
                "\"id\":\"load\",\"type\":\"stressar\",\"machineId\":\"" + second);
        String id = create(source);
        String portable = mvc.perform(get("/api/environments/" + id + "/portable")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(jsonPath("$.machineRoles[1]").value("machine-2"))
                .andReturn().getResponse().getContentAsString();
        for (String invalid : new String[] {
                portable.replace("\"machineRoles\":[\"machine-1\",\"machine-2\"]",
                        "\"machineRoles\":[\"machine-1\",\"machine-1\"]"),
                portable.replace("\"machineRole\":\"machine-1\"", "\"machineRole\":\"other\""),
                portable.replace("\"name\":\"test\"", "\"password\":\"secret\",\"name\":\"test\""),
                portable.replace("\"name\":\"test\"", "\"name\":true"),
                portable.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                "schemaVersion: 1\nname: &alias [x]\ncomponents: *alias\n"
        }) {
            mvc.perform(post("/api/environments/portable/validate")
                            .with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType("application/yaml").content(invalid))
                    .andExpect(status().isBadRequest());
        }
        String mapping = "{\"document\":" + portable + ",\"machines\":{\"machine-1\":\"" + first + "\"}}";
        mvc.perform(post("/api/environments/portable/import")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(mapping))
                .andExpect(status().isBadRequest());
        mapping = "{\"document\":" + portable + ",\"machines\":{\"machine-1\":\"" + first
                + "\",\"machine-2\":\"" + first + "\"}}";
        mvc.perform(post("/api/environments/portable/import")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(mapping))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/environments/portable/validate").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).content("x".repeat(1_048_577)))
                .andExpect(status().isPayloadTooLarge());
    }
}
