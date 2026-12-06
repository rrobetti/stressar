package com.bench.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "spring.datasource.url=jdbc:h2:mem:plans;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class PlanControllerTest {
    private static final String YAML = """
            schemaVersion: 1
            name: Mixed
            workload:
              mode: OPEN_LOOP
              distribution:
                - {queryGroup: fast, weight: 90}
                - {queryGroup: heavy, weight: 10}
            steps:
              - {type: WARMUP, targetRps: 10, durationSeconds: 30}
              - {type: LOAD, targetRps: 50, durationSeconds: 20}
            """;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    @Test
    void importsYamlAndExportsCanonicalJsonWithIndependentUpdates() throws Exception {
        String result = mvc.perform(post("/api/plans").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType("application/yaml").content(YAML))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.durationSeconds").value(50))
                .andReturn().getResponse().getContentAsString();
        String id = json.readTree(result).get("id").asText();
        String exported = mvc.perform(get("/api/plans/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.workload.distribution[1].weight").value(10))
                .andReturn().getResponse().getContentAsString();
        mvc.perform(get("/api/plans/" + id + "/yaml").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(content().string(containsString("schemaVersion: 1")));
        mvc.perform(post("/api/plans/validate").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(exported))
                .andExpect(status().isOk()).andExpect(jsonPath("$.durationSeconds").value(50));
        mvc.perform(put("/api/plans/" + id).with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType("application/yaml").content(YAML.replace("Mixed", "Changed")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("Changed"));
        mvc.perform(get("/api/plans").with(httpBasic("admin", "test-password-123")))
                .andExpect(content().string(containsString("Changed")));
        mvc.perform(delete("/api/plans/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/plans/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsUnsupportedContentOversizedInputAndUnauthenticatedChanges() throws Exception {
        mvc.perform(post("/api/plans").with(csrf()).content(YAML)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/plans").with(httpBasic("admin", "test-password-123")).content(YAML))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/plans").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .content(YAML.replace("type: LOAD", "type: DELETE_DATABASE")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", containsString("unsupported type")));
        mvc.perform(post("/api/plans").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .content("x".repeat(1_048_577)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(put("/api/plans/" + UUID.randomUUID()).with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).content(YAML)).andExpect(status().isNotFound());
    }
}
