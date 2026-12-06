package com.bench.controller;

import com.bench.controller.EnvironmentController.Link;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/environments")
class PortableEnvironmentController {
    private static final int MAX_BYTES = 1_048_576;
    private final EnvironmentController environments;
    private final Validator validator;
    private final ObjectMapper json;

    PortableEnvironmentController(EnvironmentController environments, Validator validator, ObjectMapper json) {
        this.environments = environments;
        this.validator = validator;
        this.json = json.copy()
                .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
                .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS);
    }

    record Assignment(
            @NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String id,
            @NotBlank @Size(max = 80) @Pattern(regexp = "[a-z0-9]+(?:-[a-z0-9]+)*") String type,
            @NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String machineRole,
            @Size(max = 80) @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9._+:-]*") String version) {}

    record Portable(
            @Min(1) @Max(1) int schemaVersion,
            @NotBlank @Size(max = 120) String name,
            @Size(max = 4096) String description,
            @NotNull @Size(max = 100) List<@NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String> machineRoles,
            @NotNull @Size(max = 100) List<@NotNull @Valid Assignment> components,
            @NotNull @Size(max = 500) List<@NotNull @Valid Link> links) {}

    record Import(
            @NotNull @Valid Portable document,
            @NotNull @Size(max = 100) Map<@NotBlank @Size(max = 64) @Pattern(regexp = MachineController.TAG_PATTERN) String,
                    @NotNull UUID> machines) {}

    @GetMapping(value = "/{id}/portable", produces = MediaType.APPLICATION_JSON_VALUE)
    Portable export(@PathVariable UUID id) {
        EnvironmentController.Definition definition = environments.get(id);
        Map<UUID, String> roles = new LinkedHashMap<>();
        List<Assignment> components = new ArrayList<>();
        for (EnvironmentController.Assignment component : definition.components()) {
            String role = roles.computeIfAbsent(component.machineId(), ignored -> "machine-" + (roles.size() + 1));
            components.add(new Assignment(component.id(), component.type(), role, component.version()));
        }
        return new Portable(1, definition.name(), definition.description(), List.copyOf(roles.values()), components, definition.links());
    }

    @GetMapping(value = "/{id}/portable.yaml", produces = "application/yaml")
    String exportYaml(@PathVariable UUID id) {
        Object document = json.convertValue(export(id), Object.class);
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        return new Yaml(options).dump(document);
    }

    @PostMapping("/portable/validate")
    Portable validate(HttpServletRequest request) throws IOException {
        byte[] bytes = readBody(request);
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(30);
        options.setCodePointLimit(MAX_BYTES);
        Portable document;
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            Object value = new Yaml(new SafeConstructor(options)).load(text);
            requireJsonTypes(value);
            document = json.convertValue(value, Portable.class);
        } catch (CharacterCodingException | YAMLException | IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid portable environment JSON or YAML", e);
        }
        validatePortable(document);
        return document;
    }

    @PostMapping(value = "/portable/import", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<EnvironmentController.Summary> importEnvironment(HttpServletRequest request) throws IOException {
        Import input;
        try {
            input = json.readValue(readBody(request), Import.class);
        } catch (JsonProcessingException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid import JSON or unsupported field", e);
        }
        if (input == null || !validator.validate(input).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid portable environment or machine mapping");
        }
        validatePortable(input.document());
        Set<String> roles = Set.copyOf(input.document().machineRoles());
        if (!input.machines().keySet().equals(roles)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Map every machine role exactly once");
        }
        if (new HashSet<>(input.machines().values()).size() != roles.size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Different roles must map to different machines");
        }
        return environments.createDefinition(toDefinition(input.document(), input.machines()));
    }

    private void validatePortable(Portable document) {
        if (document == null || !validator.validate(document).isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid portable environment fields");
        }
        Set<String> roles = new HashSet<>(document.machineRoles());
        if (roles.size() != document.machineRoles().size()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Duplicate machine role");
        }
        Set<String> used = document.components().stream().map(Assignment::machineRole).collect(Collectors.toSet());
        if (!roles.equals(used)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Every component must reference a declared, used machine role");
        }
        Map<String, UUID> placeholders = new HashMap<>();
        for (String role : roles) placeholders.put(role, new UUID(0, 0));
        environments.validateDefinition(toDefinition(document, placeholders));
    }

    private EnvironmentController.Definition toDefinition(Portable document, Map<String, UUID> machines) {
        List<EnvironmentController.Assignment> components = document.components().stream()
                .map(item -> new EnvironmentController.Assignment(item.id(), item.type(), machines.get(item.machineRole()), item.version()))
                .toList();
        return new EnvironmentController.Definition(document.schemaVersion(), document.name(), document.description(), components, document.links());
    }

    private byte[] readBody(HttpServletRequest request) throws IOException {
        byte[] bytes = request.getInputStream().readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Environment exceeds 1 MiB");
        return bytes;
    }

    private void requireJsonTypes(Object value) {
        if (value == null || value instanceof String || value instanceof Number || value instanceof Boolean) return;
        if (value instanceof List<?> list) {
            list.forEach(this::requireJsonTypes);
        } else if (value instanceof Map<?, ?> map) {
            map.forEach((key, item) -> {
                if (!(key instanceof String)) throw new IllegalArgumentException("Object keys must be strings");
                requireJsonTypes(item);
            });
        } else {
            throw new IllegalArgumentException("Unsupported YAML value");
        }
    }
}
