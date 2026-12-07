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
        "spring.datasource.url=jdbc:h2:mem:experiment-sql-bindings;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class ExperimentSqlBindingControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private String planDocument(String group) {
        return """
                {"schemaVersion":1,"name":"plan","workload":{"mode":"OPEN_LOOP",
                "distribution":[{"queryGroup":"%s","weight":1}]},
                "steps":[{"type":"LOAD","targetRps":1,"durationSeconds":1}]}
                """.formatted(group);
    }

    private String bindings(UUID plan, long version, String group, UUID workload) {
        return """
                {"planId":"%s","version":%d,"bindings":[{"queryGroup":"%s","sqlWorkloadId":"%s"}]}
                """.formatted(plan, version, group, workload);
    }

    @Test
    void managesBindingsWithOptimisticConcurrencyAndReferenceProtection() throws Exception {
        UUID plan = UUID.randomUUID();
        UUID environment = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        UUID workload = UUID.randomUUID();
        db.update("INSERT INTO plans VALUES (?, ?, ?, ?)", plan, "plan", 1, planDocument("read"));
        db.update("INSERT INTO environments VALUES (?, ?, ?, ?)", environment, "env", 0, "{}");
        db.update("INSERT INTO experiments (id, name, plan_id) VALUES (?, ?, ?)", experiment, "experiment", plan);
        db.update("INSERT INTO experiment_environments VALUES (?, ?, ?)", experiment, environment, 0);
        db.update("INSERT INTO sql_workloads VALUES (?, ?, ?, ?)", workload, "query", 1, "{}");
        String path = "/api/experiments/" + experiment + "/sql-bindings";
        mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.planId").value(plan.toString()));
        mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(bindings(plan, 0, "read", workload)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.bindings[0].sqlWorkloadId").value(workload.toString()));
        String cloneResponse = mvc.perform(post("/api/experiments/" + experiment + "/clone")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"clone\"}"))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("clone"))
                .andExpect(jsonPath("$.environmentIds[0]").value(environment.toString()))
                .andReturn().getResponse().getContentAsString();
        String clonedId = json.readTree(cloneResponse).path("id").asText();
        mvc.perform(get("/api/experiments/" + clonedId + "/sql-bindings").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.bindings[0].sqlWorkloadId").value(workload.toString()));
        mvc.perform(delete("/api/experiments/" + clonedId).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(bindings(plan, 0, "read", workload)))
                .andExpect(status().isConflict());
        mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(bindings(plan, 1, "read", UUID.randomUUID())))
                .andExpect(status().isConflict());
        mvc.perform(get(path).with(httpBasic("admin", "test-password-123")))
                .andExpect(jsonPath("$.version").value(1)).andExpect(jsonPath("$.bindings[0].queryGroup").value("read"));
        mvc.perform(delete("/api/sql-workloads/" + workload).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/plans/" + plan).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(planDocument("other")))
                .andExpect(status().isConflict());
        UUID otherPlan = UUID.randomUUID();
        db.update("INSERT INTO plans VALUES (?, ?, ?, ?)", otherPlan, "other", 1, planDocument("read"));
        String changedExperiment = """
                {"name":"experiment","planId":"%s","environmentIds":["%s"]}
                """.formatted(otherPlan, environment);
        mvc.perform(put("/api/experiments/" + experiment).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(changedExperiment))
                .andExpect(status().isConflict());
        mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":\"" + plan + "\",\"version\":1,\"bindings\":[]}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(2));
        mvc.perform(delete("/api/sql-workloads/" + workload).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/plans/" + plan).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(planDocument("other")))
                .andExpect(status().isOk());
        mvc.perform(put("/api/experiments/" + experiment).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(changedExperiment))
                .andExpect(status().isOk());
        mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":\"" + plan + "\",\"version\":2,\"bindings\":[]}"))
                .andExpect(status().isConflict());
    }

    @Test
    void rejectsInvalidBindingsAndRequiresSecurity() throws Exception {
        UUID plan = UUID.randomUUID(), environment = UUID.randomUUID(), experiment = UUID.randomUUID(), workload = UUID.randomUUID();
        db.update("INSERT INTO plans VALUES (?, ?, ?, ?)", plan, "plan", 1, planDocument("read"));
        db.update("INSERT INTO environments VALUES (?, ?, ?, ?)", environment, "env", 0, "{}");
        db.update("INSERT INTO experiments (id, name, plan_id) VALUES (?, ?, ?)", experiment, "experiment", plan);
        db.update("INSERT INTO experiment_environments VALUES (?, ?, ?)", experiment, environment, 0);
        db.update("INSERT INTO sql_workloads VALUES (?, ?, ?, ?)", workload, "query", 1, "{}");
        String path = "/api/experiments/" + experiment + "/sql-bindings";
        String valid = bindings(plan, 0, "read", workload);
        for (String invalid : new String[] {
                bindings(plan, 0, "missing", workload),
                valid.replace("\"version\":0,", ""),
                valid.replace("\"version\":0", "\"version\":-1"),
                valid.replace("\"version\":0", "\"version\":0.0"),
                valid.replace("\"bindings\":[", "\"bindings\":[null,"),
                valid.replace("\"queryGroup\":\"read\"", "\"queryGroup\":\"read\",\"unknown\":true"),
                valid.replace("\"bindings\":[", "\"bindings\":[{\"queryGroup\":\"read\",\"sqlWorkloadId\":\"" + workload + "\"},")
        }) {
            mvc.perform(put(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM experiment_sql_bindings WHERE experiment_id = ?",
                Integer.class, experiment));
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(put(path).with(httpBasic("admin", "test-password-123"))
                        .contentType(MediaType.APPLICATION_JSON).content(valid))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/experiments/" + UUID.randomUUID() + "/sql-bindings")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }
}
