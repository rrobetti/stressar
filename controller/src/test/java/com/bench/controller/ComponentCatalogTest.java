package com.bench.controller;

import com.bench.controller.spi.ComponentDescriptor;
import com.bench.controller.spi.ComponentProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class ComponentCatalogTest {
    @TempDir Path temp;
    private static final AtomicInteger untrustedInstances = new AtomicInteger();
    private static final AtomicInteger untrustedInitializations = new AtomicInteger();

    public static class Untrusted implements ComponentProvider {
        static { untrustedInitializations.incrementAndGet(); }
        public Untrusted() { untrustedInstances.incrementAndGet(); }
        public List<ComponentDescriptor> components() { return List.of(); }
    }

    public static class Allowed implements ComponentProvider {
        public List<ComponentDescriptor> components() {
            return List.of(new ComponentDescriptor("third-party", "Third party", "Database", "Extension"));
        }
    }

    public static class Duplicate implements ComponentProvider {
        public List<ComponentDescriptor> components() {
            return List.of(new ComponentDescriptor("postgresql", "Duplicate", "Database", "Extension"));
        }

    }

    public static class WrongVersion implements ComponentProvider {
        public int apiVersion() { return 2; }
        public List<ComponentDescriptor> components() { return List.of(); }
    }

    @Test
    void onlyInstantiatesExplicitlyTrustedProviders() {
        untrustedInstances.set(0);
        ComponentCatalog catalog = new ComponentCatalog(Allowed.class.getName(), "");
        assertTrue(catalog.list().stream().anyMatch(component -> component.id().equals("third-party")));
        assertEquals(0, untrustedInstances.get());
        assertEquals(0, untrustedInitializations.get());
        assertThrows(UnsupportedOperationException.class, () -> catalog.list().clear());
    }

    @Test
    void rejectsUnknownProvidersAndDuplicateIds() {
        assertThrows(IllegalStateException.class, () -> new ComponentCatalog("missing.Provider", ""));
        assertThrows(IllegalStateException.class, () -> new ComponentCatalog(Duplicate.class.getName(), ""));
        assertThrows(IllegalStateException.class, () -> new ComponentCatalog(WrongVersion.class.getName(), ""));
        assertThrows(IllegalArgumentException.class, () -> new ComponentCatalog("", "relative.jar"));
    }

    @Test
    void loadsOnlyEnabledProviderFromExternalJar() throws Exception {
        Path source = temp.resolve("ExternalProvider.java");
        Files.writeString(source, """
                package fixture;
                import com.bench.controller.spi.ComponentDescriptor;
                import com.bench.controller.spi.ComponentProvider;
                import java.util.List;
                public class ExternalProvider implements ComponentProvider {
                    static { System.setProperty("stressar.test.provider-loaded", "yes"); }
                    public List<ComponentDescriptor> components() {
                        return List.of(new ComponentDescriptor("external-db", "External DB", "Database", "Test"));
                    }
                }
                """);
        Path classes = Files.createDirectory(temp.resolve("classes"));
        String apiPath = Path.of(ComponentProvider.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-classpath", apiPath,
                "-d", classes.toString(), source.toString()));
        Path jar = temp.resolve("provider.jar");
        try (JarOutputStream output = new JarOutputStream(Files.newOutputStream(jar))) {
            output.putNextEntry(new JarEntry("fixture/ExternalProvider.class"));
            Files.copy(classes.resolve("fixture/ExternalProvider.class"), output);
            output.closeEntry();
            output.putNextEntry(new JarEntry("META-INF/services/com.bench.controller.spi.ComponentProvider"));
            output.write("fixture.ExternalProvider\n".getBytes(StandardCharsets.UTF_8));
            output.closeEntry();
        }
        System.clearProperty("stressar.test.provider-loaded");
        try {
            ComponentCatalog disabled = new ComponentCatalog("", jar.toString());
            assertTrue(disabled.list().stream().noneMatch(entry -> entry.id().equals("external-db")));
            assertEquals(null, System.getProperty("stressar.test.provider-loaded"));
            disabled.close();
            ComponentCatalog enabled = new ComponentCatalog("fixture.ExternalProvider", jar.toString());
            try {
                assertTrue(enabled.list().stream().anyMatch(entry -> entry.id().equals("external-db")));
                assertEquals("yes", System.getProperty("stressar.test.provider-loaded"));
            } finally {
                enabled.close();
            }
        } finally {
            System.clearProperty("stressar.test.provider-loaded");
        }
    }
}
