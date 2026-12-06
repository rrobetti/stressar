# Portable plan foundation

`bench plan validate --file plan.json` validates a version 1 JSON or YAML plan.
`bench plan convert --file plan.json --output plan.yaml` writes a new file
without overwriting an existing file. Both return a nonzero exit code for
invalid input. The original `bench` commands remain unchanged.
`examples/portable-spike-plan.json` illustrates the supported format. The
controller uses the same validator for saved plans and its browser editor.

The current interchange subset describes a named open-loop plan with positive
integer weights and one or more `WARMUP` or `LOAD` steps. Each step has positive
integer `targetRps` (logical operations per second) and `durationSeconds`.
Weights are relative, not required to sum to 100. Group names must be unique.
This format intentionally rejects unknown fields, unsupported versions and
unsupported step types instead of silently discarding them. Files are limited
to 1 MiB, YAML object construction is restricted to safe types, and duplicate
keys are rejected. Conversion does not execute content.

This is **validation and conversion only**: groups are references, not defined
SQL workloads, and no plan executor, agent, server, machine inventory or
provisioning is provided by this feature. A valid plan does not guarantee that
the referenced groups exist or that the plan can be executed. The schema must be
extended with explicit migrations when execution capabilities are added.

The existing application still targets Java 11. Java 21 is suitable for the
current Gradle 8.8 wrapper and is the intended runtime for the future controller;
the existing Gradle wrapper cannot run on Java 27.
