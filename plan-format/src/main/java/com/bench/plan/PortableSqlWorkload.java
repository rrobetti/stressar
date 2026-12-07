package com.bench.plan;

import com.google.gson.GsonBuilder;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Validated interchange for SQL definitions; parsing never executes SQL.
 */
public final class PortableSqlWorkload {
    public static final int MAX_BYTES = 1_048_576;
    private final Map<String, Object> document;
    private final SqlWorkloadConfig config;

    private PortableSqlWorkload(Map<String, Object> document, SqlWorkloadConfig config) {
        this.document = document;
        this.config = config;
    }

    public static PortableSqlWorkload parse(String source) {
        if (source.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES)
            throw new IllegalArgumentException("SQL workload exceeds 1 MiB");
        LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);
        options.setMaxAliasesForCollections(0);
        options.setNestingDepthLimit(30);
        options.setCodePointLimit(MAX_BYTES);
        Object loaded = new Yaml(new SafeConstructor(options)).load(new StringReader(source));
        if (!(loaded instanceof Map<?, ?>)) throw new IllegalArgumentException("SQL workload must be an object");
        Map<?, ?> raw = (Map<?, ?>) loaded;
        Object version = raw.get("schemaVersion");
        if (!(version instanceof Integer) || ((Integer) version) != 1)
            throw new IllegalArgumentException("Unsupported schemaVersion; expected integer 1");
        Map<String, Object> definition = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (!(entry.getKey() instanceof String)) throw new IllegalArgumentException("SQL workload keys must be strings");
            if (!"schemaVersion".equals(entry.getKey())) definition.put((String) entry.getKey(), entry.getValue());
        }
        SqlWorkloadConfig config = SqlWorkloadConfig.parse(definition);
        Map<String, Object> document = new LinkedHashMap<>();
        document.put("schemaVersion", 1);
        document.putAll(definition);
        return new PortableSqlWorkload(document, config);
    }

    public String name() { return config.getName(); }
    public int statementCount() { return config.getStatements().size(); }

    public String toJson() {
        return new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().serializeNulls().create().toJson(document);
    }

    public String toYaml() {
        DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        return new Yaml(options).dump(document);
    }
}
