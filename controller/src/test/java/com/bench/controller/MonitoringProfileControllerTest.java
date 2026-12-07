package com.bench.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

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
        "spring.datasource.url=jdbc:h2:mem:monitoring-test;DB_CLOSE_DELAY=-1"
})
@AutoConfigureMockMvc
class MonitoringProfileControllerTest {
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    HttpServer server;
    String url;
    AtomicReference<String> requestBody;
    AtomicInteger redirects;

    @BeforeEach
    void startServer() throws Exception {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0);
        url = "http://127.0.0.1:" + server.getAddress().getPort();
        requestBody = new AtomicReference<>();
        redirects = new AtomicInteger();
        server.createContext("/prom/api/v1/query", exchange -> {
            if (!"POST".equals(exchange.getRequestMethod())) throw new IllegalStateException("Expected POST");
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[{\"metric\":{\"instance\":\"host\"},\"value\":[1,\"2\"]}]}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/prom/api/v1/query_range", exchange -> {
            requestBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] body = "{\"status\":\"success\",\"data\":{\"resultType\":\"matrix\",\"result\":[{\"metric\":{\"instance\":\"host\"},\"values\":[[100,\"2\"],[110,\"NaN\"]]}]}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/redirect/api/v1/query", exchange -> {
            exchange.getResponseHeaders().set("Location", url + "/target");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/target", exchange -> { redirects.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
        server.createContext("/large/api/v1/query", exchange -> {
            byte[] body = new byte[2 * 1024 * 1024 + 1];
            exchange.sendResponseHeaders(200, body.length);
            try { exchange.getResponseBody().write(body); } catch (java.io.IOException ignored) {}
            exchange.close();
        });
        server.createContext("/invalid/api/v1/query", exchange -> {
            byte[] body = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() { server.stop(0); }

    private String create(String endpoint) throws Exception {
        String input = json.writeValueAsString(new MonitoringProfileController.Input("test profile", endpoint));
        String response = mvc.perform(post("/api/monitoring-profiles").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(input))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return json.readTree(response).path("id").asText();
    }

    @Test
    void persistsProfilesAndQueriesPrometheusWithEncodedForm() throws Exception {
        String id = create(url + "/prom");
        mvc.perform(get("/api/monitoring-profiles/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.prometheusUrl").value(url + "/prom"));
        mvc.perform(post("/api/monitoring-profiles/" + id + "/instant-query").with(httpBasic("admin", "test-password-123"))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"up{job=\\\"a&b\\\"}\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.profileId").value(id))
                .andExpect(jsonPath("$.response.data.result[0].value[1]").value("2"));
        assertEquals("query=up%7Bjob%3D%22a%26b%22%7D&timeout=10s", requestBody.get());
        mvc.perform(put("/api/monitoring-profiles/" + id).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"renamed\",\"prometheusUrl\":\"" + url + "\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("renamed"));
        mvc.perform(delete("/api/monitoring-profiles/" + id).with(httpBasic("admin", "test-password-123")).with(csrf()))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/monitoring-profiles/" + id).with(httpBasic("admin", "test-password-123")))
                .andExpect(status().isNotFound());
    }

    @Test
    void requiresAuthCsrfAndRejectsCredentialUrlsAndInvalidInputs() throws Exception {
        mvc.perform(get("/api/monitoring-profiles")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/monitoring-profiles").with(httpBasic("admin", "test-password-123"))
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
        for (String endpoint : new String[] {"http://user:password@localhost", "http://localhost/?token=x",
                "http://localhost/#fragment", "file:///etc/passwd", "http://localhost:0"}) {
            String input = json.writeValueAsString(new MonitoringProfileController.Input("test", endpoint));
            mvc.perform(post("/api/monitoring-profiles").with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(input)).andExpect(status().isBadRequest());
        }
        mvc.perform(post("/api/monitoring-profiles").with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"test\",\"prometheusUrl\":\"http://localhost\",\"token\":\"secret\"}"))
                .andExpect(status().isBadRequest());
        String id = create(url + "/prom");
        mvc.perform(post("/api/monitoring-profiles/" + id + "/instant-query")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"" + "x".repeat(4097) + "\"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/monitoring-profiles/" + id + "/instant-query")
                        .with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"up\",\"extra\":true}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void rejectsRedirectsAndOversizedResponses() throws Exception {
        for (String endpoint : new String[] {url + "/redirect", url + "/large", url + "/invalid"}) {
            String id = create(endpoint);
            mvc.perform(post("/api/monitoring-profiles/" + id + "/instant-query")
                            .with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"up\"}"))
                    .andExpect(status().isBadGateway());
        }
        assertEquals(0, redirects.get());
    }

    @Test
    void queriesBoundedRangesAndRejectsInvalidWindows() throws Exception {
        String id = create(url + "/prom");
        String path = "/api/monitoring-profiles/" + id + "/range-query";
        mvc.perform(post(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"query\":\"up{job=\\\"a&b\\\"}\",\"start\":100,\"end\":110,\"step\":10}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.response.data.result[0].values[1][1]").value("NaN"));
        assertEquals("query=up%7Bjob%3D%22a%26b%22%7D&start=100&end=110&step=10&timeout=10s", requestBody.get());
        for (String invalid : new String[] {
                "{\"query\":\"up\",\"start\":10,\"end\":9,\"step\":1}",
                "{\"query\":\"up\",\"start\":0,\"end\":604801,\"step\":60}",
                "{\"query\":\"up\",\"start\":0,\"end\":11000,\"step\":1}",
                "{\"query\":\"up\",\"start\":0,\"end\":10,\"step\":0}",
                "{\"query\":\"up\",\"start\":0,\"end\":10,\"step\":1.5}"
        }) {
            mvc.perform(post(path).with(httpBasic("admin", "test-password-123")).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(invalid))
                    .andExpect(status().isBadRequest());
        }
    }

    @Test
    void rejectsResultsWhenProfileTargetChangesDuringQuery() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        server.createContext("/wait/api/v1/query", exchange -> {
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Timed out");
                byte[] body = "{\"status\":\"success\",\"data\":{\"resultType\":\"vector\",\"result\":[]}}".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally { exchange.close(); }
        });
        String id = create(url + "/wait");
        var executor = Executors.newSingleThreadExecutor();
        try {
            var result = executor.submit(() -> mvc.perform(post("/api/monitoring-profiles/" + id + "/instant-query")
                    .with(httpBasic("admin", "test-password-123")).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"query\":\"up\"}")).andReturn());
            assertTrue(started.await(5, TimeUnit.SECONDS));
            db.update("UPDATE monitoring_profiles SET prometheus_url = ? WHERE id = ?", url, UUID.fromString(id));
            release.countDown();
            assertEquals(409, result.get(5, TimeUnit.SECONDS).getResponse().getStatus());
        } finally {
            release.countDown();
            executor.shutdownNow();
        }
    }
}
