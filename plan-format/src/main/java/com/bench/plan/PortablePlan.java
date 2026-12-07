package com.bench.plan;

import com.google.gson.GsonBuilder;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Validated interchange format. Validation does not imply execution support.
 */
public final class PortablePlan {
    private static final long MAX_BYTES = 1_048_576;
    private final Map<String, Object> document;
    private final long durationSeconds;

    private PortablePlan(Map<String, Object> document, long durationSeconds) {
        this.document = document;
        this.durationSeconds = durationSeconds;
    }

    public static PortablePlan read(Path path) throws IOException {
        if (Files.size(path) > MAX_BYTES) {
            throw new IllegalArgumentException("Plan exceeds 1 MiB");
        }
        try (InputStream input = Files.newInputStream(path)) {
            return parse(new String(input.readNBytes((int) MAX_BYTES + 1), StandardCharsets.UTF_8));
        }
    }

    public static PortablePlan parse(String source) {
        if (source.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            throw new IllegalArgumentException("Plan exceeds 1 MiB");
        }
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setCodePointLimit((int) MAX_BYTES);
        Object loaded = new Yaml(new SafeConstructor(options)).load(new StringReader(source));
        Map<String, Object> root = mapping(loaded, "plan");
        keys(root, "plan", "schemaVersion", "name", "description", "workload", "steps");
        if (integer(root.get("schemaVersion"), "schemaVersion", 1) != 1) {
            throw new IllegalArgumentException("Unsupported schemaVersion; expected 1");
        }
        text(root.get("name"), "name");
        if (root.containsKey("description")) {
            text(root.get("description"), "description");
        }
        Map<String, Object> workload = mapping(root.get("workload"), "workload");
        keys(workload, "workload", "mode", "distribution");
        if (!"OPEN_LOOP".equals(text(workload.get("mode"), "workload.mode"))) {
            throw new IllegalArgumentException("workload.mode must be OPEN_LOOP");
        }
        List<?> distribution = list(workload.get("distribution"), "workload.distribution");
        Set<String> names = new HashSet<>();
        for (int i = 0; i < distribution.size(); i++) {
            String location = "workload.distribution[" + i + "]";
            Map<String, Object> group = mapping(distribution.get(i), location);
            keys(group, location, "queryGroup", "weight");
            String name = text(group.get("queryGroup"), location + ".queryGroup");
            if (!names.add(name)) {
                throw new IllegalArgumentException(location + ": duplicate queryGroup " + name);
            }
            integer(group.get("weight"), location + ".weight", 1);
        }
        List<?> steps = list(root.get("steps"), "steps");
        long duration = 0;
        for (int i = 0; i < steps.size(); i++) {
            String location = "steps[" + i + "]";
            Map<String, Object> step = mapping(steps.get(i), location);
            keys(step, location, "type", "targetRps", "durationSeconds");
            String type = text(step.get("type"), location + ".type");
            if (!"WARMUP".equals(type) && !"LOAD".equals(type)) {
                throw new IllegalArgumentException(location + ".type: unsupported type " + type);
            }
            integer(step.get("targetRps"), location + ".targetRps", 1);
            try {
                duration = Math.addExact(duration, integer(step.get("durationSeconds"),
                        location + ".durationSeconds", 1));
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("Total duration exceeds supported range", e);
            }
        }
        return new PortablePlan(root, duration);
    }

    public void write(Path path) throws IOException {
        String filename = path.getFileName().toString().toLowerCase(Locale.ROOT);
        String output;
        if (filename.endsWith(".json")) {
            output = toJson();
        } else if (filename.endsWith(".yaml") || filename.endsWith(".yml")) {
            output = toYaml();
        } else {
            throw new IllegalArgumentException("Output must end in .json, .yaml or .yml");
        }

        Files.write(path, output.getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE_NEW);
    }

        public String toJson() {
            return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(document);
        }

        public String toYaml() {
            DumperOptions options = new DumperOptions();
            options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
            return new Yaml(options).dump(document);
        }

    public String name() {
        return (String) document.get("name");
    }

    public int stepCount() {
        return ((List<?>) document.get("steps")).size();
    }

    public long durationSeconds() {
        return durationSeconds;
    }

    private static Map<String, Object> mapping(Object value, String location) {
        if (!(value instanceof Map<?, ?>)) {
            throw new IllegalArgumentException(location + " must be an object");
        }
        Map<?, ?> map = (Map<?, ?>) value;
        for (Object key : map.keySet()) {
            if (!(key instanceof String)) {
                throw new IllegalArgumentException(location + " keys must be strings");
            }
        }
        @SuppressWarnings("unchecked")
        Map<String, Object> result = (Map<String, Object>) map;
        return result;
    }

    private static void keys(Map<String, Object> value, String location, String... allowed) {
        Set<String> valid = new HashSet<>(Arrays.asList(allowed));
        for (String key : value.keySet()) {
            if (!valid.contains(key)) {
                throw new IllegalArgumentException(location + ": unknown field " + key);
            }
        }
    }

    private static List<?> list(Object value, String location) {
        if (!(value instanceof List<?>) || ((List<?>) value).isEmpty()) {
            throw new IllegalArgumentException(location + " must be a non-empty array");
        }
        return (List<?>) value;
    }

    private static String text(Object value, String location) {
        if (!(value instanceof String) || ((String) value).trim().isEmpty()) {
            throw new IllegalArgumentException(location + " must be a non-empty string");
        }
        return (String) value;
    }

    private static long integer(Object value, String location, long minimum) {
        if (!(value instanceof Number)) {
            throw new IllegalArgumentException(location + " must be an integer");
        }
        try {
            long number = new BigDecimal(value.toString()).longValueExact();
            if (number < minimum) {
                throw new IllegalArgumentException(location + " must be at least " + minimum);
            }
            return number;
        } catch (ArithmeticException | NumberFormatException e) {
            throw new IllegalArgumentException(location + " must be a supported integer", e);
        }
    }
}
