# Implementation checklist

- [x] Inventory existing source, configuration, workload, metrics and Ansible areas.
- [x] Record initial architectural boundaries and implementation sequence.
- [x] Add a limited, versioned JSON/YAML plan validator and converter to the existing CLI.
- [x] Add a loopback-only Java 21 Spring Boot controller with authentication and persistent basic machine definitions.
- [x] Add persistent basic plan definitions with shared JSON/YAML validation, import/export and a step editor.
- [x] Bound the existing open-loop worker queue by default and report saturation, queued cancellations and worker delays.
- [x] Add version-checked local open-loop rate updates that retain the running worker pool.
- [x] Add an explicitly approved CLI-only custom SQL transaction workload with fixed typed JDBC parameters.
- [x] Persist and edit versioned SQL workload definitions through the controller API and UI, with JSON/YAML import/export.
- [x] Generate seeded, uniformly distributed signed 64-bit SQL parameters with inclusive bounds in CLI workloads.
- [x] Capture a single exact integer result and bind it in later statements within the same CLI SQL transaction.
- [x] Validate a JDBC update count and roll back the CLI SQL transaction on mismatch.
- [x] Validate a SQL result-set row count and roll back the CLI SQL transaction on mismatch.
- [ ] Connect dynamic updates to authenticated agents, synchronized distributed execution and recorded timelines.
- [x] Add bounded SSH connectivity checks using controller-local keys and existing known hosts.
- [x] Add basic Linux discovery over the same bounded SSH path and persist its latest result per machine.
- [x] Add a bounded noninteractive root/sudo-true privilege probe with stale-target protection.
- [x] Add machine labels and groups, preserving existing records and older API updates.
- [x] Merge replica histograms in the CLI aggregation path, reject incomplete inputs, and summarize repetitions separately.
- [x] Use concurrent data structures for latency samples and error-type recording.
- [x] Merge replica histograms and exact error counts in the Ansible report rather than averaging percentiles.
- [x] Make individual collector snapshots and interval snapshot/reset atomic; export the histogram captured with the final summary.
- [x] Derive each timeseries row's counters, rates and latency percentiles from the same interval snapshot, including the first row.
- [x] Attribute built-in workload metrics to the phase at operation start or true open-loop dispatch, including queued and in-flight warmup work.
- [x] Attribute open-loop dispatch diagnostics to the selected phase; retain shutdown loss counts across phases.
- [ ] Address phase-boundary attribution and synchronization between cumulative and interval collectors.
- [x] Add persistent manual, per-inventory-record reservations with exclusive acquisition and stale-release protection.
- [ ] Machine SSH credential storage, password authentication, broader permission discovery and execution-managed reservations.
- [x] Expose a read-only catalogue of component type names through the API and UI, extensible by explicitly trusted metadata providers.
- [x] Persist basic environment definitions, component-to-machine assignments and directed links; prevent deletion of referenced machines.
- [x] Import/export basic portable environments in JSON/YAML with explicit machine-role remapping.
- [x] Preview editor component assignments and directed links using an interactive topology chart and text alternative.
- [x] Persist and edit local experiment definitions referencing one plan and ordered environments, protecting referenced definitions from deletion.
- [x] Capture and retain local, immutable plan/environment/inventory configuration snapshots with concurrent-edit isolation.
- [x] Preview the legacy Ansible inventory groups for supported assignments, with explicit omissions and safety warnings.
- [ ] Implement provisioning providers, component schemas, supported versions and lifecycle operations.
- [ ] Implement visual topology editing and compatibility validation, and expand portability for future environment configuration.
- [ ] Complete detailed security, data model, API and execution design as each phase is implemented.
- [ ] Phase 1: Java 21 controller, persistent metadata, authenticated API and UI, machine inventory, JSON/YAML portability.
- [ ] Phase 2: component catalogue, environments, safe provisioning and lifecycle management.
- [ ] Phase 3: durable execution, plan designer, templates, sweeps and history.
- [ ] Phase 4: configurable workloads, dynamic distributed control and simultaneous runs.
- [ ] Phase 5: monitoring integration, live metrics, comparison and reporting.
- [ ] Phase 6: plugins, advanced flow control, resilience experiments and statistics.
- [ ] Verify backward compatibility and end-to-end acceptance against real infrastructure.

Unchecked items are not implemented; this checklist is not a claim of feature
availability. Existing benchmark functionality remains independently available.
