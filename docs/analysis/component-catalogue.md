# Component catalogue metadata SPI

The controller exposes `GET /api/components` and a searchable catalogue page.
The built-in entries and extensions are **metadata only**: no entry grants
installation, configuration, health checks, lifecycle operations or workload
execution. These capabilities and component-specific version schemas remain
unimplemented.

Trusted extensions implement `com.bench.controller.spi.ComponentProvider`.
Version 1 supplies `ComponentDescriptor` records with an ID, name, category and
description. IDs must be unique lowercase ASCII words separated by hyphens, at
most 80 characters. Names, categories and descriptions must be nonempty,
without control characters, and at most 120, 80 and 500 characters respectively.
The controller rejects duplicate IDs, invalid descriptors, unsupported API
versions and configured providers that cannot be found.
Providers are instantiated once at startup and have no lifecycle callback;
they should not start background work or hold external resources.

Example provider:

```java
package example;

import com.bench.controller.spi.ComponentDescriptor;
import com.bench.controller.spi.ComponentProvider;
import java.util.List;

public class ExampleProvider implements ComponentProvider {
    public List<ComponentDescriptor> components() {
        return List.of(new ComponentDescriptor("example-db", "Example DB",
                "Database", "Example catalogue metadata"));
    }
}
```

Compile against `controller/build/libs/controller-plain.jar` using Java 21 and
package the class in a JAR containing
`META-INF/services/com.bench.controller.spi.ComponentProvider` with the line
`example.ExampleProvider`. The provider needs a public no-argument constructor.
Build the controller first with `./gradlew build`. For example:

```sh
export STRESSAR_COMPONENTS_PLUGIN_JARS=/absolute/path/to/trusted-provider.jar
export STRESSAR_COMPONENTS_TRUSTED_PROVIDERS=example.ExampleProvider
java -jar controller/build/libs/controller.jar
```

`STRESSAR_ADMIN_PASSWORD` is still required. Use a comma-separated list to
enable multiple provider class names. A provider present on the classpath is not
instantiated by the catalogue unless its exact class name is configured.
Changes require a controller restart.

**Security:** A plugin JAR is executable code with the controller's privileges,
not a sandbox. Only configure JARs and dependencies explicitly trusted by the
administrator. The comma-separated plugin JAR paths must be absolute regular
JAR files. They are loaded through a dedicated class loader only when providers
are explicitly enabled; plugin dependencies must also be listed. Restart after
changing either setting.
