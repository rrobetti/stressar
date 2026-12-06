package com.bench.controller;

import com.bench.controller.spi.ComponentDescriptor;
import com.bench.controller.spi.ComponentProvider;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.ServiceLoader;
import java.util.Set;
import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

@Service
class ComponentCatalog {
    private final List<ComponentDescriptor> components;
    private final URLClassLoader pluginLoader;

    ComponentCatalog(@Value("${stressar.components.trusted-providers:}") String configuredProviders,
                     @Value("${stressar.components.plugin-jars:}") String configuredJars) {
        Set<String> trusted = new HashSet<>();
        Arrays.stream(configuredProviders.split(",")).map(String::trim).filter(value -> !value.isEmpty())
                .forEach(trusted::add);
        List<ComponentDescriptor> entries = new ArrayList<>(List.of(
                new ComponentDescriptor("postgresql", "PostgreSQL", "Database", "Relational database"),
                new ComponentDescriptor("mysql", "MySQL", "Database", "Relational database"),
                new ComponentDescriptor("open-j-proxy", "Open J Proxy", "Database proxy", "JDBC database proxy"),
                new ComponentDescriptor("pgbouncer", "PgBouncer", "Connection pool", "PostgreSQL connection pool"),
                new ComponentDescriptor("haproxy", "HAProxy", "Load balancer", "TCP load balancer"),
                new ComponentDescriptor("stressar", "STRESSAR", "Load generator", "STRESSAR benchmark process"),
                new ComponentDescriptor("prometheus", "Prometheus", "Monitoring", "Metrics collection"),
                new ComponentDescriptor("grafana", "Grafana", "Monitoring", "Dashboard visualization"),
                new ComponentDescriptor("node-exporter", "Node Exporter", "Exporter", "Host metrics exporter"),
                new ComponentDescriptor("postgres-exporter", "PostgreSQL Exporter", "Exporter", "PostgreSQL metrics exporter")
        ));
        List<URL> jars = pluginJars(configuredJars);
        URLClassLoader external = trusted.isEmpty() || jars.isEmpty() ? null
                : new URLClassLoader(jars.toArray(URL[]::new), ComponentProvider.class.getClassLoader());
        try {
            if (!trusted.isEmpty()) {
                ClassLoader loader = external == null ? ComponentProvider.class.getClassLoader() : external;
                for (ServiceLoader.Provider<ComponentProvider> provider : ServiceLoader.load(ComponentProvider.class, loader).stream().toList()) {
                    if (trusted.remove(provider.type().getName())) {
                        ComponentProvider instance = provider.get();
                        if (instance.apiVersion() != ComponentProvider.API_VERSION) {
                            throw new IllegalStateException("Unsupported component provider API: " + provider.type().getName());
                        }
                        List<ComponentDescriptor> provided = instance.components();
                        if (provided == null) throw new IllegalStateException("Component provider returned null");
                        entries.addAll(provided);
                    }
                }
            }
            if (!trusted.isEmpty()) throw new IllegalStateException("Trusted component providers not found: " + trusted);
            Set<String> ids = new HashSet<>();
            for (ComponentDescriptor entry : entries) {
                if (entry == null || entry.id() == null || !entry.id().matches("[a-z0-9]+(?:-[a-z0-9]+)*")
                        || entry.id().length() > 80 || !validText(entry.name(), 120)
                        || !validText(entry.category(), 80) || !validText(entry.description(), 500)
                        || !ids.add(entry.id())) {
                    throw new IllegalStateException("Invalid or duplicate component descriptor");
                }
            }
        } catch (RuntimeException | Error e) {
            if (external != null) {
                try {
                    external.close();
                } catch (IOException closeError) {
                    e.addSuppressed(closeError);
                }
            }
            throw e;
        }
        components = List.copyOf(entries);
        pluginLoader = external;
    }

    List<ComponentDescriptor> list() {
        return components;
    }

    private boolean validText(String value, int maxLength) {
        return value != null && !value.isBlank() && value.length() <= maxLength
                && value.chars().noneMatch(Character::isISOControl);
    }

    private List<URL> pluginJars(String configuredJars) {
        List<URL> urls = new ArrayList<>();
        for (String value : configuredJars.split(",")) {
            if (value.isBlank()) continue;
            try {
                Path path = Path.of(value.trim());
                if (!path.isAbsolute() || path.getFileName() == null || !path.getFileName().toString().endsWith(".jar")
                        || !Files.isRegularFile(path)) {
                    throw new IllegalArgumentException("Plugin path must be an absolute regular JAR: " + path);
                }
                urls.add(path.toRealPath().toUri().toURL());
            } catch (IOException e) {
                throw new IllegalArgumentException("Cannot access component plugin JAR: " + value, e);
            }
        }
        return urls;
    }

    @PreDestroy
    void close() throws IOException {
        if (pluginLoader != null) pluginLoader.close();
    }
}
