package com.bench.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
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
        "spring.datasource.url=jdbc:h2:mem:sql-workloads;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class SqlWorkloadControllerTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;

    private static final String DOCUMENT = """
            {"schemaVersion":1,"name":"lookup","queryTimeoutSeconds":5,
             "statements":[{"name":"find","sql":"SELECT ?, ?","parameters":[
               {"type":"LONG_UNIFORM","min":-9223372036854775808,"max":9223372036854775807},{"type":"NULL"}],
               "capture":{"variable":"id","column":1}},
               {"name":"use","sql":"UPDATE accounts SET id = ?","parameters":[{"type":"LONG_VARIABLE","name":"id"}],
                "expectedUpdateCount":9223372036854775807}]}
            """;

    private String create(String body) throws Exception {
        String response = mvc.perform(post("/api/sql-workloads").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.statementCount").value(2))
                .andReturn().getResponse().getContentAsString();
        return json.readTree(response).get("id").asText();
    }

    @Test
    void managesPortableDefinitionsAndPreservesExactNumbers() throws Exception {
        String id = create(DOCUMENT);
        String saved = mvc.perform(get("/api/sql-workloads/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(Long.MAX_VALUE, json.readTree(saved).at("/statements/0/parameters/0/max").longValue());
        assertEquals(Long.MIN_VALUE, json.readTree(saved).at("/statements/0/parameters/0/min").longValue());
        assertEquals(Long.MAX_VALUE, json.readTree(saved).at("/statements/1/expectedUpdateCount").longValue());
        String yaml = mvc.perform(get("/api/sql-workloads/" + id + "/yaml").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String roundtrip = mvc.perform(post("/api/sql-workloads/validate").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType("application/yaml").content(yaml))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(json.readTree(saved), json.readTree(roundtrip));
        mvc.perform(put("/api/sql-workloads/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(DOCUMENT.replace("lookup", "updated")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("updated"));
        mvc.perform(put("/api/sql-workloads/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(DOCUMENT.replace("\"type\":\"LONG_UNIFORM\"", "\"type\":\"UNSUPPORTED\"")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/sql-workloads/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(jsonPath("$.name").value("updated"));
        mvc.perform(delete("/api/sql-workloads/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/sql-workloads/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsAmbiguousUnsafeAndOversizedDocuments() throws Exception {
        for (String invalid : new String[] {
                DOCUMENT.replace("\"schemaVersion\":1", "\"schemaVersion\":2"),
                DOCUMENT.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
                DOCUMENT.replace("\"schemaVersion\":1", "\"schemaVersion\":1,\"schemaVersion\":1"),
                DOCUMENT.replace("\"name\":\"lookup\"", "\"password\":\"secret\",\"name\":\"lookup\""),
                DOCUMENT.replace("9223372036854775807", "9223372036854775808"),
                DOCUMENT.replace("\"type\":\"LONG_UNIFORM\"", "\"type\":\"DECIMAL\""),
                DOCUMENT.replace("\"sql\":\"SELECT ?, ?\"", "\"sql\":\"SELECT ?, ?\",\"script\":\"echo bad\""),
                DOCUMENT.replace("\"name\":\"id\"}]", "\"name\":\"missing\"}]"),
                DOCUMENT.replace("\"column\":1", "\"column\":0"),
                DOCUMENT.replace("\"expectedUpdateCount\":9223372036854775807", "\"expectedUpdateCount\":-1"),
                DOCUMENT.replace("\"expectedUpdateCount\":9223372036854775807", "\"expectedUpdateCount\":\"1\""),
                DOCUMENT.replace("\"capture\":{\"variable\":\"id\",\"column\":1}", "\"capture\":{\"variable\":\"id\",\"column\":1},\"expectedUpdateCount\":1"),
                DOCUMENT.replace("\"capture\":{\"variable\":\"id\",\"column\":1}", "\"capture\":{\"variable\":\"id\",\"column\":1},\"expectedRowCount\":1"),
                DOCUMENT.replace("\"expectedUpdateCount\":9223372036854775807", "\"expectedRowCount\":-1"),
                DOCUMENT.replace("\"expectedUpdateCount\":9223372036854775807", "\"expectedRowCount\":1,\"expectedUpdateCount\":1"),
                "schemaVersion: 1\nname: &alias [x]\nstatements: *alias\n"
        }) {
            mvc.perform(post("/api/sql-workloads/validate").with(httpBasic("admin", "test-password-123"))
                            .with(csrf()).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/sql-workloads").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).content("x".repeat(1_048_577)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(post("/api/sql-workloads/validate").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).content(new byte[] {(byte) 0xc3, (byte) 0x28}))
                .andExpect(status().isBadRequest());
    }

    @Test
    void roundTripsExpectedResultRowCount() throws Exception {
        String document = DOCUMENT.replace("\"expectedUpdateCount\":9223372036854775807",
                "\"expectedRowCount\":9223372036854775807");
        String id = create(document);
        String yaml = mvc.perform(get("/api/sql-workloads/" + id + "/yaml").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String roundtrip = mvc.perform(post("/api/sql-workloads/validate").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType("application/yaml").content(yaml))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertEquals(Long.MAX_VALUE, json.readTree(roundtrip).at("/statements/1/expectedRowCount").longValue());
    }

    @Test
    void requiresAuthenticationAndCsrf() throws Exception {
        mvc.perform(get("/api/sql-workloads")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/sql-workloads").with(httpBasic("admin", "test-password-123"))
                        .content(DOCUMENT.getBytes(StandardCharsets.UTF_8)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/sql-workloads/" + UUID.randomUUID()).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }
}
