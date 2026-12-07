# STRESSAR

STRESSAR benchmarks JDBC database configurations and provides an emerging web
controller for inventory and experiment definitions. The existing CLI supports
HikariCP, Open J Proxy and PgBouncer scenarios, multiple workloads, load modes
and histogram-based results.

## Run the UI

Install **JDK 25**, then from the repository root (the Gradle wrapper downloads
Gradle 9.1.0 automatically):

```bash
./gradlew :controller:bootJar
export STRESSAR_ADMIN_PASSWORD='replace-with-a-unique-password-of-at-least-12-characters'
java -jar controller/build/libs/controller.jar
```

Check `./gradlew --version` if Gradle selects a different JVM; set `JAVA_HOME`
to your JDK 25 installation. Java 25 is also required to run the controller.
The benchmark CLI retains Java 11 bytecode compatibility.

Open **http://127.0.0.1:8080/** and sign in as `admin` using that password.
The controller listens on loopback and stores its H2 database under
`~/.stressar/controller`. It does not provide TLS; remote access requires
properly configured TLS termination and access controls. Supply passwords via a
secret manager in real deployments.

Machine registration only saves inventory details. SSH checks use the
controller account's existing SSH key or agent and preverified `known_hosts`.
An SSH password can be stored separately in the credential vault, but it is
**not used** for SSH, provisioning or copying a key to the target. For vault
setup and security limitations, see the [controller guide](docs/analysis/controller.md).

The controller is a work in progress: it does not yet provision machines or
execute experiments. See the [implementation checklist](docs/analysis/checklist.md).

## Benchmark CLI

```bash
./gradlew installDist
build/install/stressar/bin/bench --help
build/install/stressar/bin/bench run --config examples/w2-open-loop-500rps.yaml --output results/
```

The example requires a configured database. See the [runbook](docs/RUNBOOK.md)
for database initialization and operational commands.

## Documentation

- [Benchmarking protocol](docs/BENCHMARKING_GUIDE.md) and [deployment guide](docs/DEPLOYMENT_GUIDE.md)
- [Configuration](docs/CONFIG.md), [metrics](docs/METRICS.md) and [result formats](docs/RESULTS_FORMAT.md)
- [Ansible automation](ansible/README.md) and [installation guides](docs/install/README.md)
- [Portable plans](docs/analysis/portable-plans.md) and [architecture](docs/analysis/architecture.md)
- [Adding scenarios](docs/ADDING_NEW_TESTS.md), [rationale](docs/RATIONALE.md) and [parameter decisions](docs/PARAMETER_DECISIONS.md)

See [LICENSE](LICENSE).
