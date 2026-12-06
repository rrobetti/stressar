package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.UUID;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.httpBasic;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

@SpringBootTest(properties = {
        "stressar.admin.password=test-password-123",
        "spring.datasource.url=jdbc:h2:mem:machines;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class MachineControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @MockitoBean SshConnectivityTester ssh;

    @Test
    void authenticatesAndRequiresCsrfForMutations() throws Exception {
        mvc.perform(get("/api/machines")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/machines").with(httpBasic("admin", "incorrect"))).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123"))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isForbidden());
    }

    @Test
    void validatesAndStoresMachineWithoutAcceptingSecrets() throws Exception {
        String machine = "{\"name\":\"node\",\"host\":\"127.0.0.1\",\"sshPort\":22,\"sshUsername\":\"bench\","
                + "\"labels\":[\"ssd\"],\"groups\":[\"loadgen\"]}";
        String response = mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("node"))
                .andExpect(jsonPath("$.labels[0]").value("ssd"))
                .andReturn().getResponse().getContentAsString();
        String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response).get("id").asText();
        mvc.perform(post("/api/machines/" + id + "/connectivity")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CONNECTED"));
        org.mockito.Mockito.verify(ssh).test(org.mockito.ArgumentMatchers.argThat(machineValue ->
                machineValue.id().equals(UUID.fromString(id))));
        org.mockito.Mockito.when(ssh.checkPrivileges(org.mockito.ArgumentMatchers.any()))
                .thenReturn(MachinePrivileges.Status.SUDO_TRUE_ALLOWED);
        mvc.perform(post("/api/machines/" + id + "/privileges")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUDO_TRUE_ALLOWED"))
                .andExpect(jsonPath("$.host").value("127.0.0.1"))
                .andExpect(jsonPath("$.sshUsername").value("bench"));
        mvc.perform(post("/api/machines/" + id + "/privileges")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.when(ssh.discover(org.mockito.ArgumentMatchers.any()))
                .thenReturn(Map.of("os", "Ubuntu", "cpuCores", "8"));
        mvc.perform(post("/api/machines/" + id + "/discovery")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.os").value("Ubuntu"))
                .andExpect(jsonPath("$.cpuCores").value("8"));
        mvc.perform(post("/api/machines/" + id + "/discovery")
                        .with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isForbidden());
        org.mockito.Mockito.verify(ssh).discover(org.mockito.ArgumentMatchers.argThat(machineValue ->
                machineValue.id().equals(UUID.fromString(id))));
        mvc.perform(get("/api/machines/" + id + "/discovery").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.details.os").value("Ubuntu"))
                .andExpect(jsonPath("$.capturedAt").isNotEmpty());
        mvc.perform(get("/api/machines").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(content().string(containsString(id)));
        mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"renamed\",\"host\":\"127.0.0.1\",\"sshPort\":22,\"sshUsername\":\"bench\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("renamed"))
                .andExpect(jsonPath("$.labels[0]").value("ssd"))
                .andExpect(jsonPath("$.groups[0]").value("loadgen"));
        mvc.perform(get("/api/machines/" + id + "/discovery").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.details.os").value("Ubuntu"));
        mvc.perform(get("/api/machines").with(httpBasic("admin", "test-password-123")))
                .andExpect(content().string(containsString("renamed")));
        mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(machine.replace("\"name\"", "\"password\":\"secret\",\"name\"")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").value("Invalid JSON or unsupported field"));
        mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(machine.replace("127.0.0.1", "host;cmd")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", containsString("host")));
        mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(machine.replace("ssd", "bad label")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error", containsString("labels")));
        mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content(machine.replace("127.0.0.1", "other-host")))
                .andExpect(status().isOk());
        mvc.perform(get("/api/machines/" + id + "/discovery").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/machines/" + id + "/discovery")
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/machines/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        org.junit.jupiter.api.Assertions.assertEquals(0, db.queryForObject(
                "SELECT COUNT(*) FROM machine_discoveries WHERE machine_id = ?", Integer.class, UUID.fromString(id)));
        mvc.perform(delete("/api/machines/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNotFound());
    }

    @Test
    void rejectsDiscoveryIfTargetChangedDuringSshCall() throws Exception {
        String machine = "{\"name\":\"race\",\"host\":\"first\",\"sshPort\":22,\"sshUsername\":\"bench\"}";
        String response = mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response).get("id").asText();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        org.mockito.Mockito.when(ssh.discover(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
            return Map.of("os", "Ubuntu");
        });
        var executor = Executors.newSingleThreadExecutor();
        try {
            var result = executor.submit(() -> mvc.perform(post("/api/machines/" + id + "/discovery")
                    .with(httpBasic("admin", "test-password-123")).with(csrf())).andReturn());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123"))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine.replace("first", "second")))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123"))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine))
                    .andExpect(status().isOk());
            release.countDown();
            org.junit.jupiter.api.Assertions.assertEquals(409, result.get(5, TimeUnit.SECONDS).getResponse().getStatus());
            mvc.perform(get("/api/machines/" + id + "/discovery").with(httpBasic("admin", "test-password-123")))
                    .andExpect(status().isNotFound());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void rejectsPrivilegeResultIfTargetChangedDuringProbe() throws Exception {
        String machine = "{\"name\":\"privilege-race\",\"host\":\"first\",\"sshPort\":22,\"sshUsername\":\"bench\"}";
        String response = mvc.perform(post("/api/machines").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String id = new com.fasterxml.jackson.databind.ObjectMapper().readTree(response).get("id").asText();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        org.mockito.Mockito.when(ssh.checkPrivileges(org.mockito.ArgumentMatchers.any())).thenAnswer(invocation -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Test timed out");
            return MachinePrivileges.Status.ROOT;
        });
        var executor = Executors.newSingleThreadExecutor();
        try {
            var result = executor.submit(() -> mvc.perform(post("/api/machines/" + id + "/privileges")
                    .with(httpBasic("admin", "test-password-123")).with(csrf())).andReturn());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123"))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine.replace("first", "second")))
                    .andExpect(status().isOk());
            mvc.perform(put("/api/machines/" + id).with(httpBasic("admin", "test-password-123"))
                            .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(machine))
                    .andExpect(status().isOk());
            release.countDown();
            org.junit.jupiter.api.Assertions.assertEquals(409, result.get(5, TimeUnit.SECONDS).getResponse().getStatus());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
