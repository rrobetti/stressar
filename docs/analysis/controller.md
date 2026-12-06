# Controller foundation

The separate `controller` Gradle project uses Java 21 and Spring Boot 3.5.7
with Spring-managed dependency versions, H2 file storage, Bootstrap 5.3.8 and
jQuery 3.7.1. The existing benchmark CLI remains in the root project and
continues targeting Java 11. Build both with Java 21:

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
Only machine name, host, port and SSH username are stored. No credential entry,
SSH connection, discovery, reservation or provisioning is implemented.

The UI supports creation, editing, cloning and removal of machine definitions.
The same functionality is exposed via authenticated `GET` and `POST`
`/api/machines`, and `PUT` and `DELETE` `/api/machines/{id}`. API clients may
use HTTP Basic authentication; obtain a CSRF token from `GET /api/csrf`, retain
the session cookie and send the returned token in the returned header name for
modifying requests. These are management credentials and must only be sent over
a trusted, encrypted connection. Unknown JSON fields are rejected, including
password fields. The controller does not yet implement credential storage or
export and must not be used to store secrets in machine names.

The UI and API are an inventory foundation, not a working benchmark
orchestration platform. The plan validator is currently a separate CLI feature;
it is not connected to this controller.
