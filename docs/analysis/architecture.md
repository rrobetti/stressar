# Distributed orchestration: architecture and implementation analysis

## Baseline

The original STRESSAR baseline was a Gradle Java 11 application whose entry point is
`com.bench.cli.BenchmarkCLI`. Picocli commands load YAML benchmark configuration
and run existing JDBC workloads using HikariCP, OJP or PgBouncer connection
providers. The runner supports closed-loop and true open-loop generators.
Metrics include interval series and HDR histograms; the histogram aggregator
merges histograms rather than averaging percentiles. Existing Ansible roles and
playbooks target PostgreSQL, OJP, PgBouncer, HAProxy and benchmark machines.
Documentation and example configurations describe a specific comparative
benchmark rather than a general orchestration service.

The existing command line, configuration formats, generators, collectors,
histogram artifacts and Ansible automation are assets to retain. The current
runner is designed around individual benchmark invocations, not a persistent,
remotely controlled multi-step execution. Existing playbooks and inventory
assumptions are not a safe general-purpose provisioning API. Existing benchmark
networking assumptions do not establish security for a management plane.

### Concrete integration findings

* `BenchmarkRunner` creates a connection provider, workload and load generator
  for one run and switches workload metric collectors after warmup. Its
  general generator API only exposes start/stop. The open-loop generator now
  has a local, version-checked rate update that preserves its worker pool, but
  it is not connected to the CLI, controller or a remote control protocol.
  Built-in generators retain the selected collectors for queued and in-flight
  work across the boundary, as do open-loop dispatch diagnostics. Forced
  shutdown loss counters deliberately cover all phases. A distributed engine
  will need coordinated phase identity across agents.
* `TrueOpenLoopLoadGenerator` uses absolute scheduling and records missed slots.
  It now bounds its worker queue by default and exposes queue rejections,
  forced cancellations and aggregate worker wait separately from dispatcher
  scheduling delay. Explicit legacy unbounded mode exists for compatibility.
  SQL mixes now have per-group cumulative measurement-phase counts and latency
  histograms, but no group timeseries or automatic cross-replica merging. The
  collector does not provide per-operation queue-delay histograms. Local rate changes are applied by the
  dispatcher on its next iteration; already queued operations are not removed,
  and there is no coordinated timestamp or durable update history yet. SQL mix
  workloads also have version-checked local weight updates, which are not
  connected to a CLI control channel, controller or agents.
* `HistogramAggregator` merges HDR histogram counts, while
  `SystemMetricsCollector` measures the local bench JVM rather than remote
  database machines. Prometheus infrastructure metrics must be attributed to
  the machines that produced them, not inferred from that JVM.
* Connection and workload factories are switches over built-in types; adapting
  them requires a compatible provider boundary rather than a controller
  dependency on the OJP driver.
* Existing `setup.yml` uses fixed inventory groups and includes database
  initialization and snapshot restoration, and `teardown.yml` stops services
  and resets database statistics. These operations are not interchangeable
  with general safe environment teardown. Some existing scripts interpolate
  credentials and shell commands and use `ignore_errors`; they require a
  security and idempotency review before controller use.
* The baseline has YAML CLI examples and JUnit tests, but no controller,
  authenticated remote protocol or end-to-end distributed integration tests.
  The initial controller and portable-plan subset added here do not close those
  gaps.

## Boundaries and decisions

* Keep the CLI as the distribution entry point and introduce the controller as
  an explicitly invoked service; do not make OJP a controller prerequisite.
* Use one Spring Boot process, with backend-owned domain validation and
  orchestration. Remote load generators remain lightweight Java processes.
* Use H2 file storage for metadata and filesystem artifacts for bulky raw data.
  Persist immutable execution snapshots and actual events separately from
  editable definitions. Do not mark interrupted runs successful on restart.
* Model machine identity separately from secrets; exported documents must not
  contain credentials. SSH host keys must be verified, and privileged and
  destructive operations require explicit authorization.
* Portable documents use versioned JSON, with YAML as an interchange format.
  Validate the version and reject unsupported features rather than silently
  accepting or executing them. Imported executable content requires approval.
* Execute provisioning through reviewed Ansible integration with generated
  inventory and variables, bounded subprocesses and redacted output; preview
  operations before applying them. Existing teardown is not a general
  destructive-cleanup contract.
* The execution engine owns state transitions, cancellation, reservations,
  timeouts and event recording, independently of the UI. Do not retry operations
  whose transaction outcome is unknown. Agent control needs authenticated,
  encrypted management traffic, versioned updates and reconciliation.
* Treat RPS as logical operations per second, global by default. Preserve missed
  scheduling and dispatch measurements; merge compatible histograms, never
  percentiles. Distinguish warmup, measurements and operations crossing phase
  boundaries. Native interval data remains authoritative for short steps.
* Component metadata, workload and step providers should have versioned
  extension contracts. Plugins and scripts are trusted executable code, not a
  security sandbox.

## Proposed domain and interfaces

Machine, component definition, environment, workload, plan and monitoring
profile are editable resources. An experiment binds a plan to environments and
parameters. An execution stores immutable input snapshots, state, steps,
timestamped events and artifact references. REST endpoints expose the same
validation and execution services used by headless commands; live events should
use SSE or WebSocket. Static Bootstrap/jQuery/ECharts assets may call those
endpoints but must not implement execution rules. Design imports and API
validation around explicit schema versions and actionable errors.

## Implementation sequence

1. Establish Java 25 controller builds, controller security and persistence,
   versioned portable definitions, machine inventory and a minimal usable UI.
2. Introduce component metadata and topology validation, then safe Ansible
   preview and opt-in lifecycle operations.
3. Add durable plan execution, templates, event history and parameter sweeps.
4. Add configurable workloads and authenticated long-running agent control,
   with coordinated updates that preserve generator and pool state.
5. Integrate monitoring, actual live metrics, histogram-based comparisons and
   reporting.
6. Add trusted plugins, advanced flow control and bounded, recoverable faults.

Each phase needs focused automated tests and documentation; security and
backward compatibility are prerequisites throughout, not a later phase.
The acceptance scenario requires real infrastructure and must not be claimed
until verified end to end.
