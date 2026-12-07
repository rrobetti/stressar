package com.bench.controller;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/monitoring-profiles")
class MonitoringProfileController {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final Validator validator;
    private final PrometheusClient prometheus;

    MonitoringProfileController(JdbcTemplate db, ObjectMapper json, Validator validator, PrometheusClient prometheus) {
        this.db = db;
        this.json = StrictJson.copy(json);
        this.validator = validator;
        this.prometheus = prometheus;
    }

    record Input(@NotBlank @Size(max = 120) String name, @NotBlank @Size(max = 2048) String prometheusUrl) {}
    record Profile(UUID id, String name, String prometheusUrl) {}
    record Query(@NotBlank @Size(max = 4096) String query) {}
    record RangeQuery(@NotBlank @Size(max = 4096) String query,
                      @NotNull @Min(0) Long start, @NotNull @Min(0) Long end,
                      @NotNull @Min(1) @Max(604800) Long step) {}
    record QueryResult(UUID profileId, String prometheusUrl, JsonNode response) {}

    @GetMapping
    List<Profile> list() {
        return db.query("SELECT id, name, prometheus_url FROM monitoring_profiles ORDER BY name, id",
                (rs, row) -> new Profile(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)));
    }

    @GetMapping("/{id}")
    Profile get(@PathVariable UUID id) {
        List<Profile> profiles = db.query("SELECT id, name, prometheus_url FROM monitoring_profiles WHERE id = ?",
                (rs, row) -> new Profile(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3)), id);
        if (profiles.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Monitoring profile not found");
        return profiles.get(0);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Profile> create(HttpServletRequest request) throws IOException {
        Input input = parse(request, Input.class);
        validateUrl(input.prometheusUrl());
        Profile profile = new Profile(UUID.randomUUID(), input.name(), input.prometheusUrl());
        db.update("INSERT INTO monitoring_profiles VALUES (?, ?, ?)", profile.id(), profile.name(), profile.prometheusUrl());
        return ResponseEntity.status(HttpStatus.CREATED).body(profile);
    }

    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE)
    Profile update(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        Input input = parse(request, Input.class);
        validateUrl(input.prometheusUrl());
        if (db.update("UPDATE monitoring_profiles SET name = ?, prometheus_url = ? WHERE id = ?",
                input.name(), input.prometheusUrl(), id) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Monitoring profile not found");
        return get(id);
    }

    @DeleteMapping("/{id}")
    ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (db.update("DELETE FROM monitoring_profiles WHERE id = ?", id) == 0)
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Monitoring profile not found");
        return ResponseEntity.noContent().build();
    }

    @PostMapping(value = "/{id}/instant-query", consumes = MediaType.APPLICATION_JSON_VALUE)
    QueryResult query(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        Query input = parse(request, Query.class);
        Profile profile = get(id);
        JsonNode response = prometheus.instantQuery(validateUrl(profile.prometheusUrl()), input.query());
        if (!get(id).prometheusUrl().equals(profile.prometheusUrl()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Prometheus target changed during query");
        return new QueryResult(id, profile.prometheusUrl(), response);
    }

    @PostMapping(value = "/{id}/range-query", consumes = MediaType.APPLICATION_JSON_VALUE)
    QueryResult rangeQuery(@PathVariable UUID id, HttpServletRequest request) throws IOException {
        RangeQuery input = parse(request, RangeQuery.class);
        if (input.end() < input.start() || input.end() - input.start() > 604800
                || (input.end() - input.start()) / input.step() + 1 > 11000)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid range: maximum span is 7 days and 11000 points per series");
        Profile profile = get(id);
        JsonNode response = prometheus.rangeQuery(validateUrl(profile.prometheusUrl()), input.query(),
                input.start(), input.end(), input.step());
        if (!get(id).prometheusUrl().equals(profile.prometheusUrl()))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Prometheus target changed during query");
        return new QueryResult(id, profile.prometheusUrl(), response);
    }

    private <T> T parse(HttpServletRequest request, Class<T> type) throws IOException {
        byte[] body = request.getInputStream().readNBytes(16385);
        if (body.length > 16384) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Request exceeds 16 KiB");
        T value;
        try {
            value = json.readValue(body, type);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid JSON or unsupported field", e);
        }
        if (value == null || !validator.validate(value).isEmpty())
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid monitoring input");
        return value;
    }

    static URI validateUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (!("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                    || uri.getHost() == null || uri.getRawUserInfo() != null || uri.getRawQuery() != null
                    || uri.getRawFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535)
                throw new IllegalArgumentException("Invalid URL");
            return uri;
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Prometheus URL must be an HTTP(S) URL without credentials, query or fragment");
        }
    }
}
