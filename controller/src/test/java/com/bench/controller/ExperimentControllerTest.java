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
import static org.hamcrest.Matchers.hasItem;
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
        "spring.datasource.url=jdbc:h2:mem:experiments;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class ExperimentControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private UUID plan() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO plans (id, name, duration_seconds, document) VALUES (?, ?, ?, ?)",
                id, "plan", 1, "{}");
        return id;
    }

    private UUID environment() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                id, "environment", 0, "{}");
        return id;
    }

    private String document(UUID plan, UUID first, UUID second) {
        return """
                {"name":"test","description":"comparison","planId":"%s","environmentIds":["%s","%s"]}
                """.formatted(plan, first, second);
    }

    private String create(String body) throws Exception {
        String response = mvc.perform(post("/api/experiments").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asText();
    }

    @Test
    void managesOrderedReferencesAndProtectsReferencedDefinitions() throws Exception {
        UUID plan = plan();
        UUID first = environment();
        UUID second = environment();
        String id = create(document(plan, second, first));
        mvc.perform(get("/api/experiments/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.environmentIds[0]").value(second.toString()))
                .andExpect(jsonPath("$.environmentIds[1]").value(first.toString()));
        mvc.perform(get("/api/experiments").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + id + "')].environmentCount").value(hasItem(2)));
        mvc.perform(delete("/api/plans/" + plan).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/environments/" + first).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/experiments/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(document(plan, first, second)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.environmentIds[0]").value(first.toString()));
        mvc.perform(delete("/api/experiments/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/plans/" + plan).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(delete("/api/environments/" + first).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/experiments/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsInvalidInputAndRollsBackMissingReferences() throws Exception {
        UUID plan = plan();
        UUID first = environment();
        UUID second = environment();
        String valid = document(plan, first, second);
        String id = create(valid);
        for (String invalid : new String[] {
                valid.replace("\"name\":\"test\"", "\"name\":\" \""),
                valid.replace("\"name\":\"test\"", "\"name\":123"),
                valid.replace("\"name\":\"test\"", "\"password\":\"secret\",\"name\":\"test\""),
                valid.replace("\"name\":\"test\"", "\"name\":\"test\",\"name\":\"other\""),
                valid.replace(second.toString(), first.toString()),
                valid.replace("\"" + first + "\",\"" + second + "\"", ""),
                valid.replace("\"" + first + "\"", "null"),
                valid + "{}"
        }) {
            mvc.perform(post("/api/experiments").with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/experiments").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(" ".repeat(16385)))
                .andExpect(status().isPayloadTooLarge());
        for (String invalid : new String[] {
                valid.replace(second.toString(), UUID.randomUUID().toString()),
                valid.replace(plan.toString(), UUID.randomUUID().toString())
        }) {
            long before = db.queryForObject("SELECT COUNT(*) FROM experiments", Long.class);
            mvc.perform(post("/api/experiments").with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isConflict());
            assertEquals(before, db.queryForObject("SELECT COUNT(*) FROM experiments", Long.class));
            mvc.perform(put("/api/experiments/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isConflict());
        }
        mvc.perform(get("/api/experiments/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(jsonPath("$.planId").value(plan.toString()))
                .andExpect(jsonPath("$.environmentIds[0]").value(first.toString()))
                .andExpect(jsonPath("$.environmentIds[1]").value(second.toString()));
        assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM experiment_environments WHERE experiment_id = ?",
                Integer.class, UUID.fromString(id)));
    }

    @Test
    void requiresAuthenticationAndCsrf() throws Exception {
        mvc.perform(get("/api/experiments")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/experiments").with(httpBasic("admin", "test-password-123"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }
}
