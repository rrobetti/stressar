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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
        "spring.datasource.url=jdbc:h2:mem:reservations;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class MachineReservationControllerTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;

    private UUID machine() {
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, "node", "localhost", 22, "bench");
        return id;
    }

    private String reserve(UUID machine) throws Exception {
        return mvc.perform(post("/api/machines/" + machine + "/reservations")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"benchmark\"}"))
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void reservesExclusivelyProtectsTargetAndRejectsStaleRelease() throws Exception {
        UUID machine = machine();
        String first = json.readTree(reserve(machine)).get("id").asText();
        mvc.perform(get("/api/machine-reservations").with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].actor").value("admin"));
        mvc.perform(post("/api/machines/" + machine + "/reservations")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"other\"}"))
                .andExpect(status().isConflict());
        String update = "{\"name\":\"renamed\",\"host\":\"changed\",\"sshPort\":22,\"sshUsername\":\"bench\"}";
        mvc.perform(put("/api/machines/" + machine).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isConflict());
        mvc.perform(put("/api/machines/" + machine).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update.replace("changed", "localhost")))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/machines/" + machine).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isConflict());
        mvc.perform(delete("/api/machines/" + machine + "/reservations/" + first)
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        String second = json.readTree(reserve(machine)).get("id").asText();
        mvc.perform(delete("/api/machines/" + machine + "/reservations/" + first)
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNotFound());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM machine_reservations WHERE id = ?", Integer.class, UUID.fromString(second)));
        mvc.perform(delete("/api/machines/" + machine + "/reservations/" + second)
                        .with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(put("/api/machines/" + machine).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(update))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/machines/" + machine).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
    }

    @Test
    void concurrentRequestsProduceExactlyOneReservation() throws Exception {
        UUID machine = machine();
        var executor = Executors.newFixedThreadPool(2);
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);
        try {
            var tasks = java.util.stream.IntStream.range(0, 2).mapToObj(index -> executor.submit(() -> {
                ready.countDown();
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start timed out");
                return mvc.perform(post("/api/machines/" + machine + "/reservations")
                                .with(httpBasic("admin", "test-password-123")).with(csrf())
                                .contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"race\"}"))
                        .andReturn().getResponse().getStatus();
            })).toList();
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            var statuses = java.util.Set.of(tasks.get(0).get(10, TimeUnit.SECONDS), tasks.get(1).get(10, TimeUnit.SECONDS));
            assertEquals(java.util.Set.of(201, 409), statuses);
            assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM machine_reservations WHERE machine_id = ?",
                    Integer.class, machine));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void validatesAuthorizationAndInput() throws Exception {
        UUID machine = machine();
        mvc.perform(get("/api/machine-reservations")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/machines/" + machine + "/reservations").with(httpBasic("admin", "test-password-123"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"test\"}"))
                .andExpect(status().isForbidden());
        for (String invalid : new String[] {"{}", "{\"purpose\":\" \"}", "{\"purpose\":\"" + "x".repeat(121) + "\"}",
                "{\"purpose\":\"test\",\"password\":\"secret\"}", "{\"purpose\":\"test\",\"purpose\":\"another\"}",
                "{\"purpose\":42}", "{\"purpose\":\"test\"}{}"}) {
            mvc.perform(post("/api/machines/" + machine + "/reservations")
                            .with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/machines/" + machine + "/reservations")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("x".repeat(4097)))
                .andExpect(status().isPayloadTooLarge());
        mvc.perform(post("/api/machines/" + UUID.randomUUID() + "/reservations")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"purpose\":\"test\"}"))
                .andExpect(status().isNotFound());
    }
}
