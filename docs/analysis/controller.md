# Controller foundation

The separate `controller` Gradle project targets Java 25 and uses Spring Boot 3.5.7
with Spring-managed dependency versions, H2 file storage, Bootstrap 5.3.8,
jQuery 3.7.1 and Apache ECharts 5.6.0. The existing benchmark CLI remains in the root project and
continues targeting Java 11. Build both with JDK 25 and the Gradle 9.1.0 wrapper;
running the controller requires Java 25:

```sh
./gradlew build
export STRESSAR_ADMIN_PASSWORD='choose-a-long-unique-password'
java -jar controller/build/libs/controller.jar
```

Open `http://127.0.0.1:8080/` and sign in as `admin`. The password is mandatory,
must contain at least 12 characters, and is not stored in the database. Use an
appropriate secret manager to supply it in real deployments. The controller
listens on loopback by default. It does not configure TLS: never expose it
directly on an untrusted network. A properly configured TLS termination and
access control layer is required before remote access. The controller has a
single administrator and is not yet a multi-user authorization system.

The H2 database defaults to `~/.stressar/controller`; make that directory
accessible only to the controller account and back it up while the server is
stopped. Use Spring's `spring.datasource.url` configuration to relocate it.
Machine name, host, port, SSH username, labels and groups are stored. Labels
and groups are non-secret simple identifiers (up to 32 entries each, 64
characters per entry); do not put credentials in them. Existing databases gain
empty metadata columns on startup. Formal versioned database migrations,
discovery history and provisioning are not implemented.

The UI supports creation, editing, cloning and removal of machine definitions.
The same functionality is exposed via authenticated `GET` and `POST`
`/api/machines`, and `PUT` and `DELETE` `/api/machines/{id}`. API clients may
use HTTP Basic authentication; obtain a CSRF token from `GET /api/csrf`, retain
the session cookie and send the returned token in the returned header name for
modifying requests. These are management credentials and must only be sent over
a trusted, encrypted connection. Unknown JSON fields are rejected, including
password fields. Never put secrets in machine names or other inventory fields.

Machine credentials can be entered separately in the inventory UI or through
authenticated, CSRF-protected `PUT /api/machines/{id}/credentials/{kind}`.
Supported kinds are `SSH_PASSWORD`, `SSH_PRIVATE_KEY`, `SSH_KEY_PASSPHRASE`,
and `SUDO_PASSWORD`. Set `STRESSAR_CREDENTIALS_MASTER_KEY` to a securely
generated, base64-encoded random 32-byte key (for example, generate one with
`openssl rand -base64 32` and deliver it through a secret manager). Keep it
outside the database and source control, restrict access, and back it up
securely: losing it makes stored credentials unrecoverable. Invalid keys prevent
startup; missing or mismatched keys prevent writes. Key rotation is not yet
supported.

The vault encrypts each value with AES-256-GCM and binds it to the machine ID
and credential kind. `GET /api/machines/{id}/credentials` returns only the key
status, target, versions and configured kinds, never the secret. PUT takes
`secret`, `targetVersion` and `expectedRevision`; DELETE on the same kind
takes the latter two as query parameters. Reload the status after a conflict.
Changing host, port or username requires deleting all credentials first;
deleting a machine deletes its credential rows. Credentials are excluded from
snapshots and are not copied when cloning machines.

Encryption does not protect against a compromised controller or access to both
the database and master key. Plaintext may remain in browser, JVM or request
handling memory; database pages, transaction logs and backups are not securely
erased on deletion. Do not log request bodies. Stored credentials are **not
yet used** by SSH checks, discovery or provisioning.

The **Test SSH** action and `POST /api/machines/{id}/connectivity` run a bounded
OpenSSH check using the controller account's default SSH keys or agent. OpenSSH
must be installed and the host key must already be trusted in that account's
`~/.ssh/known_hosts` (including `[host]:port` for nonstandard ports). Verify host
keys out of band before adding them. The controller does not add or replace
host keys. It ignores SSH configuration files, disables interactive/password
authentication, forwarding and system-wide known hosts. Connectivity checks run
only `/bin/true` remotely. Checks have a 15-second deadline and at most four run
concurrently. Failure reports deliberately do not expose raw SSH output; check
the network, known host key and controller identity on failure. A successful
check does not verify sudo, reservations or provisioning.
The controller logs the actor, machine ID and outcome; a durable audit facility
is not yet implemented. Check targets carefully before initiating a connection.

The **Check sudo** action and authenticated, CSRF-protected
`POST /api/machines/{id}/privileges` use the same bounded SSH path. They check
the SSH user's UID and, if it is not root and `sudo` is found on standard
system paths, run only
`sudo -n /usr/bin/true`. A success proves that this particular command succeeded
without an interactive prompt at that moment, not that other commands or
provisioning operations are permitted. A failure may indicate a required
password, policy denial or another sudo error. The check can generate sudo
audit entries or affect sudo's authentication timestamp. Results are not
stored; the response includes the target and is rejected if the registered SSH
target changed during the probe. No credentials are entered or returned.

The **Discover** action and authenticated, CSRF-protected
`POST /api/machines/{id}/discovery` use the same SSH restrictions and run a
fixed read-only Linux probe without sudo. It reports OS, kernel, architecture,
online CPU cores, memory, root filesystem capacity, interface names, Java and
Docker versions, and the OS-reported time synchronization state. Values that
cannot be obtained are explicitly `unavailable`; clock state is not a measured
offset, and Docker version does not prove daemon availability. Output is bounded
and validated. The latest result and its capture time are stored in H2 and
available from authenticated `GET /api/machines/{id}/discovery`. Changing the
SSH host, port or username invalidates the stored result; an in-flight discovery
whose target has changed fails instead of saving stale data. Discovery is not
used to determine reservation status.
It does not check privileges, all disks, addresses, installed databases or
other software, and has not been validated against remote infrastructure.

The environment page and authenticated
`GET /api/environments/{id}/ansible-inventory-preview` provide a read-only
mapping of supported assignments to the legacy Ansible groups: PostgreSQL to
`db`, Open J Proxy to `ojp`, PgBouncer to `pgbouncer`, HAProxy to `haproxy`, and
STRESSAR to `loadgen`. Machine UUIDs become inventory aliases and SSH targets
become host variables. A machine may appear in multiple groups; repeated
components in the same group on a machine collapse to one host. The response
lists omitted component types and warnings explicitly.

This is a snapshot for inspection, not a provisioning plan or a guarantee of
safety. It does not check reservations or duplicate physical targets. It does
not generate a `control` group, credentials, component versions,
configuration, topology links, sudo settings or host-key policy; targets may
change after the preview. It does not validate compatibility, connectivity or
the safety of the existing playbooks. In particular, the legacy `init-db` tasks
can drop a database. Review every target, variable, playbook and host-key policy
independently before using any part of the preview. Controller-managed Ansible
execution and provisioning are not implemented.

The inventory page supports manual reservations. The authenticated API lists
them with `GET /api/machine-reservations`, creates one with
`POST /api/machines/{id}/reservations` and JSON `{"purpose":"..."}`, and
releases it with `DELETE /api/machines/{id}/reservations/{reservationId}`.
Mutations require CSRF protection. Purpose is non-secret text, at most 120
characters; request bodies are limited to 4 KiB. Acquisition is exclusive per
inventory record and a release must identify the current reservation, so an old
release cannot remove a newer one. A reserved record cannot be deleted or have
its SSH target changed. Reservations survive controller restarts and must be
released manually; they have no expiry and are not yet integrated with runs,
provisioning or access control. They do not prove a host is reachable or idle,
stop external activity, or detect multiple inventory records referring to the
same physical machine. Discovery and SSH checks are not blocked by them.

The test plans page supports editing workload group weights and ordering warmup
and load steps, plus importing and exporting the restricted version 1 format.
The authenticated `/api/plans` API accepts JSON or YAML in POST and PUT bodies
and stores canonical JSON; GET `/api/plans/{id}` returns JSON and
`/api/plans/{id}/yaml` returns YAML. POST `/api/plans/validate` validates without
saving. The browser editor rejects integers beyond JavaScript's exact integer
range; the CLI and API support the wider signed 64-bit range. See
`portable-plans.md` for the supported schema and its limitations.

The SQL workloads page and authenticated `/api/sql-workloads` API manage
version 1 definitions containing named SQL statements, typed JDBC parameters
and optional integer result captures. POST and PUT accept JSON or YAML up to 1 MiB; GET `/{id}` returns
JSON, GET `/{id}/yaml` returns YAML, and POST `/validate` validates without
saving. Mutations and validation require CSRF protection. The raw-text editor
avoids converting 64-bit parameter values through JavaScript numbers. The API
and UI only store definitions: neither validation, import nor saving executes
SQL, connects to a database or approves later execution.

Definitions and exports are not encrypted or redacted. Do not put credentials
or secrets in SQL, parameters or names. Review imported SQL before using it.
The controller cannot yet run these definitions as part of plans; for
the current CLI-only execution and approval requirements, see `docs/CONFIG.md`.
An exported definition can be copied under `workload.sql` in a CLI YAML config.

The experiments page and authenticated `/api/experiments` API create, list,
read, update and delete definitions binding a plan to one to 100 distinct,
ordered environments. A definition has `name`, optional `description`,
`planId` and `environmentIds`; POST and PUT accept JSON up to 16 KiB.
Referenced plans and environments cannot be deleted while referenced.
Updates are transactional; missing references produce a conflict.
These are local editable references, not immutable execution snapshots:
changes to a referenced plan or environment affect the definition. Order is
stored but no execution or comparison semantics are implemented. Saving does
not reserve machines, validate topology, provision, connect to hosts or run a
benchmark. Experiment portability and execution are not yet supported; do not
put secrets in names or descriptions.

Experiment SQL bindings connect plan query-group names to saved SQL workload
definitions through the editor or `GET` and `PUT
/api/experiments/{id}/sql-bindings`. PUT takes `planId`, the current `version`
and a `bindings` array of `queryGroup` and `sqlWorkloadId` objects. It replaces
the complete binding set and increments the version; a stale plan or version
returns a conflict. Group names must exist in the plan and be at most 1024
characters; at most 100 groups may be bound. Unbound groups are allowed.
Referenced SQL definitions cannot be deleted, bound groups cannot be removed
from the plan, and bindings must be cleared before changing the experiment's
plan. Saving a binding does not validate SQL against a database or approve
execution. These are mutable local references; portable packages and controller
workload execution are not implemented. `POST /api/experiments/{id}/clone` with
`{"name":"..."}` copies its bindings, plan and environment references
transactionally; the clone starts an independent binding version. The browser
binding editor supports plans with at most 1000 groups and rejects versions it
cannot represent exactly.

The experiments page can also capture a local configuration snapshot using
`POST /api/experiments/{id}/snapshots`. Authenticated
`GET /api/experiment-snapshots` lists snapshots, `GET /{id}` reads one and
`DELETE /{id}` deletes it. A snapshot stores the experiment name and
description, current plan, bound SQL definitions, ordered environments and explicitly selected
non-secret inventory fields including host and SSH username. Capture uses an
H2 serializable transaction so concurrent edits do not mix versions. It is
limited to 16 MiB and survives deletion of the source definitions. Snapshots
are stored unencrypted in H2 and may contain local addresses and sensitive
free text; review before sharing. They are not portable exports, execution
records, approval, validation of readiness or evidence that anything ran.
Existing snapshots created before SQL bindings were introduced do not include
them. Snapshots do not include credentials, monitoring configuration, actual
changes, outcomes, metrics or artifacts. SQL is executable content and may
contain sensitive values; capture does not approve it. Retention is manual.

For a snapshot whose every plan group is bound to SQL, the **View CLI SQL mix**
link and authenticated `GET /api/experiment-snapshots/{id}/sql-mix` return a
`workload` object fragment with the captured group order, weights and SQL. Copy
it under `workload` in a CLI configuration and provide connection and load
settings separately. This is a read-only preview: it does not translate plan
steps or environments, execute or approve SQL, or validate database access.
The CLI still requires `--allow-custom-sql`. Incomplete bindings, older
snapshots without bindings, or plans incompatible with CLI mix limits return
HTTP 422 rather than a partial mix. JSON numbers must be preserved exactly
when editing, especially outside JavaScript's safe integer range. The
fragment can contain sensitive SQL or parameter values; review it before
sharing or execution.

The monitoring page and authenticated `/api/monitoring-profiles` endpoints
store named Prometheus base URLs. POST creates a profile, GET lists or reads,
PUT updates and DELETE removes one. POST `/{id}/instant-query` accepts
`{"query":"up"}` and returns the profile ID, queried URL and Prometheus JSON.
POST `/{id}/range-query` takes `query`, `start`, `end` and `step`; the latter
three are integer Unix seconds and a positive integer step in seconds. Ranges
are limited to seven days and 11,000 points per series. The monitoring page
can chart a recent range as returned by Prometheus, without interpolation or
aggregation, with a raw JSON text alternative. The browser chart rejects more
than 100 series or 100,000 samples and native histogram series; non-finite
samples are gaps. The API still returns the raw range response.
The optional browser refresh waits 15 seconds after each completed query,
pauses while the page is hidden and stops on query or chart errors, field
changes or explicit unchecking. It uses the browser clock for the range and
displays the UTC end time. It is not a server-side collector; closing the page
stops it and no samples are persisted.
Mutations and queries require CSRF protection. Queries are sent as form-encoded
POSTs to the base URL's `api/v1/query` or `api/v1/query_range`, preserving any URL path prefix. A changed
or deleted target invalidates an in-flight result. Input is limited to 16 KiB
and PromQL to 4096 characters; at most four requests wait concurrently, the
client waits at most 15 seconds, requests a 10-second Prometheus query timeout,
and accepts at most 2 MiB of response data. Redirects and configured proxies are
not used. Upstream errors and invalid responses are reported without exposing
upstream error bodies. A timeout or disconnect cannot guarantee cancellation of
work already running on Prometheus.

Only HTTP(S) URLs without userinfo, query strings or fragments are accepted;
authentication and custom CA configuration are not provided. Use HTTPS with a
certificate trusted by the controller JVM for remote servers. Profiles are
stored unencrypted; do not put credentials in URLs, paths, names or queries.
Queries and results may themselves contain sensitive data. This is an
administrator-controlled outbound connection to any reachable HTTP(S) host,
including loopback and private networks, not an SSRF sandbox. Protect controller
access and restrict its network egress as appropriate. Expensive queries can
load Prometheus. This integration does not install Prometheus/Grafana, collect
time series in the background, associate metrics with machines or experiments, or retain
results. It has only been exercised against a local test server, not a real
Prometheus deployment.

The authenticated `GET /api/components` and component catalogue page expose a
read-only list of initial component type names and categories. Trusted Java SPI
providers may add catalogue metadata; see `component-catalogue.md`. Entries do
not imply support for installation, configuration, lifecycle operations, version
validation or health checks. Provisioning providers and component schemas
remain to be implemented.

The environments page and authenticated `/api/environments` API provide basic
create, list, read, update and delete operations for a version 1 JSON definition.
Each definition has a name, optional description, component instances with a
unique ID, catalogue type, local machine ID and optional informational version,
and directed links between component IDs. Unknown fields, unknown component
types, invalid or duplicate links, missing machines, oversized inputs and invalid
schema versions are rejected. Saving assignments and their machine references is
transactional, and an assigned machine cannot be deleted until it is unassigned.
Credentials are not accepted as fields; descriptions and other text must not
contain secrets. The version is not checked against software releases, and links
do not establish or validate network connectivity. Machine IDs are local to the
controller; this local representation must not be shared across controllers.
The portable API and UI export a separate JSON or YAML representation that
replaces machine IDs with role names. Import validates the document, then
requires an explicit mapping of every role to a distinct registered machine.
Components sharing a role remain colocated. The editor previews its current
assignments and directed links in an interactive chart with a text alternative;
positions are not saved and edits are made in the form. The chart does not
validate connectivity or compatibility. Visual topology editing, compatibility
checks, provisioning and execution are not implemented.

Portable exports are `GET /api/environments/{id}/portable` (JSON) and
`GET /api/environments/{id}/portable.yaml` (YAML). Submit either format to
`POST /api/environments/portable/validate` to obtain normalized JSON, then
submit `{"document": <normalized JSON>, "machines": {"machine-1": "<UUID>"}}`
to `POST /api/environments/portable/import`, supplying every role and no extras.
Validation and import are authenticated and CSRF-protected; inputs are limited
to 1 MiB. Version 1 covers only the basic component assignments and directed
links described above, not settings, credentials, provisioning or execution.
All descriptions and identifiers are exported verbatim: never put credentials
or other secrets in these fields. Version validation and machine compatibility
are not performed; a known catalogue type does not imply it can be deployed.

The UI and API are a foundation, not a working benchmark orchestration platform.
The controller cannot execute plans or verify that named groups exist.
