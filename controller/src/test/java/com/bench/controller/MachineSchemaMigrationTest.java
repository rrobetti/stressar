package com.bench.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.UUID;
import java.util.List;
import java.util.Map;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MachineSchemaMigrationTest {
    @TempDir Path temp;
    @Test
    void addsMetadataToExistingMachinesWithoutLosingData() {
        var dataSource = new DriverManagerDataSource("jdbc:h2:mem:migration;DB_CLOSE_DELAY=-1", "sa", "");
        var db = new JdbcTemplate(dataSource);
        db.execute("CREATE TABLE machines (id UUID PRIMARY KEY, name VARCHAR(120) NOT NULL, "
                + "host VARCHAR(253) NOT NULL, ssh_port INTEGER NOT NULL, ssh_username VARCHAR(64) NOT NULL)");
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines VALUES (?, 'existing', 'host', 22, 'bench')", id);
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(dataSource);
        migration.execute(dataSource);
        assertEquals("existing", db.queryForObject("SELECT name FROM machines WHERE id = ?", String.class, id));
        assertEquals("[]", db.queryForObject("SELECT labels FROM machines WHERE id = ?", String.class, id));
        assertEquals("[]", db.queryForObject("SELECT machine_groups FROM machines WHERE id = ?", String.class, id));
        assertEquals(0L, db.queryForObject("SELECT target_version FROM machines WHERE id = ?", Long.class, id));
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM machine_discoveries", Integer.class));
    }

    @Test
    void discoverySurvivesReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("inventory") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        new ResourceDatabasePopulator(new ClassPathResource("schema.sql")).execute(db.getDataSource());
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, "node", "host", 22, "bench");
        var store = new MachineDiscoveryStore(db, new ObjectMapper());
        store.save(new MachineController.Machine(id, "node", "host", 22, "bench", List.of(), List.of(), 0),
                Map.of("os", "Ubuntu"));
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        assertEquals("Ubuntu", new MachineDiscoveryStore(reopened, new ObjectMapper()).find(id).details().get("os"));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void environmentReferencesSurviveReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("environments") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID machine = UUID.randomUUID();
        UUID environment = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                machine, "node", "host", 22, "bench");
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                environment, "environment", 1, "{\"schemaVersion\":1}");
        db.update("INSERT INTO environment_machines (environment_id, machine_id) VALUES (?, ?)", environment, machine);
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertEquals("{\"schemaVersion\":1}", reopened.queryForObject(
                "SELECT document FROM environments WHERE id = ?", String.class, environment));
        assertEquals(1, reopened.queryForObject(
                "SELECT COUNT(*) FROM environment_machines WHERE environment_id = ? AND machine_id = ?",
                Integer.class, environment, machine));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void reservationsSurviveReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("reservations") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID machine = UUID.randomUUID();
        UUID reservation = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                machine, "node", "host", 22, "bench");
        db.update("INSERT INTO machine_reservations (id, machine_id, purpose, actor, created_at) VALUES (?, ?, ?, ?, ?)",
                reservation, machine, "test", "admin", "2026-01-01T00:00:00Z");
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertEquals(reservation, reopened.queryForObject(
                "SELECT id FROM machine_reservations WHERE machine_id = ?", UUID.class, machine));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void sqlWorkloadDefinitionsSurviveReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("sql-workloads") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID id = UUID.randomUUID();
        String document = "{\"schemaVersion\":1,\"name\":\"read\",\"statements\":[{\"name\":\"select\",\"sql\":\"SELECT 1\"}]}";
        db.update("INSERT INTO sql_workloads (id, name, statement_count, document) VALUES (?, ?, ?, ?)",
                id, "read", 1, document);
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertEquals(document, reopened.queryForObject("SELECT document FROM sql_workloads WHERE id = ?", String.class, id));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void monitoringProfilesSurviveReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("monitoring") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO monitoring_profiles VALUES (?, ?, ?)", id, "local", "http://localhost:9090");
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertEquals("http://localhost:9090",
                reopened.queryForObject("SELECT prometheus_url FROM monitoring_profiles WHERE id = ?", String.class, id));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void encryptedCredentialsAndVerifierSurviveReopeningFileDatabase() throws Exception {
        String url = "jdbc:h2:file:" + temp.resolve("credential-vault") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID id = UUID.randomUUID();
        db.update("INSERT INTO machines (id, name, host, ssh_port, ssh_username) VALUES (?, ?, ?, ?, ?)",
                id, "node", "host", 22, "bench");
        var vault = new CredentialVault("AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=");
        byte[] plaintext = "credential-test".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var sealed = vault.seal(id, "SSH_PASSWORD", plaintext);
        db.update("UPDATE credential_vault SET verifier = ? WHERE id = 1", vault.verifier());
        db.update("INSERT INTO machine_credentials (machine_id, kind, nonce, ciphertext) VALUES (?, ?, ?, ?)",
                id, "SSH_PASSWORD", sealed.nonce(), sealed.ciphertext());
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertTrue(java.security.MessageDigest.isEqual(vault.verifier(),
                reopened.queryForObject("SELECT verifier FROM credential_vault WHERE id = 1", byte[].class)));
        var stored = reopened.queryForMap("SELECT nonce, ciphertext FROM machine_credentials WHERE machine_id = ?", id);
        assertArrayEquals(plaintext, vault.open(id, "SSH_PASSWORD",
                new CredentialVault.Sealed((byte[]) stored.get("NONCE"), (byte[]) stored.get("CIPHERTEXT"))));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void experimentReferencesSurviveReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("experiments") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID plan = UUID.randomUUID();
        UUID environment = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        UUID workload = UUID.randomUUID();
        db.update("INSERT INTO plans (id, name, duration_seconds, document) VALUES (?, ?, ?, ?)", plan, "plan", 1, "{}");
        db.update("INSERT INTO environments (id, name, component_count, document) VALUES (?, ?, ?, ?)",
                environment, "environment", 0, "{}");
        db.update("INSERT INTO experiments (id, name, plan_id) VALUES (?, ?, ?)", experiment, "experiment", plan);
        db.update("INSERT INTO experiment_environments (experiment_id, environment_id, position) VALUES (?, ?, ?)",
                experiment, environment, 0);
        db.update("INSERT INTO sql_workloads (id, name, statement_count, document) VALUES (?, ?, ?, ?)",
                workload, "read", 1, "{}");
        db.update("INSERT INTO experiment_sql_bindings (experiment_id, query_group, sql_workload_id) VALUES (?, ?, ?)",
                experiment, "read", workload);
        db.update("UPDATE experiments SET sql_bindings_version = 1 WHERE id = ?", experiment);
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertEquals(plan, reopened.queryForObject("SELECT plan_id FROM experiments WHERE id = ?", UUID.class, experiment));
        assertEquals(environment, reopened.queryForObject(
                "SELECT environment_id FROM experiment_environments WHERE experiment_id = ? ORDER BY position",
                UUID.class, experiment));
        assertEquals(workload, reopened.queryForObject(
                "SELECT sql_workload_id FROM experiment_sql_bindings WHERE experiment_id = ? AND query_group = ?",
                UUID.class, experiment, "read"));
        assertEquals(1L, reopened.queryForObject("SELECT sql_bindings_version FROM experiments WHERE id = ?",
                Long.class, experiment));
        reopened.execute("SHUTDOWN");
    }

    @Test
    void experimentSnapshotsSurviveReopeningFileDatabase() {
        String url = "jdbc:h2:file:" + temp.resolve("snapshots") + ";DB_CLOSE_ON_EXIT=FALSE";
        var db = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        var migration = new ResourceDatabasePopulator(new ClassPathResource("schema.sql"));
        migration.execute(db.getDataSource());
        UUID snapshot = UUID.randomUUID();
        UUID experiment = UUID.randomUUID();
        db.update("INSERT INTO experiment_snapshots (id, experiment_id, experiment_name, captured_at, document) "
                        + "VALUES (?, ?, ?, ?, ?)", snapshot, experiment, "test", "2026-01-01T00:00:00.000000000Z",
                "{\"schemaVersion\":1}");
        db.execute("SHUTDOWN");
        var reopened = new JdbcTemplate(new DriverManagerDataSource(url, "sa", ""));
        migration.execute(reopened.getDataSource());
        assertEquals("{\"schemaVersion\":1}", reopened.queryForObject(
                "SELECT document FROM experiment_snapshots WHERE id = ?", String.class, snapshot));
        reopened.execute("SHUTDOWN");
    }
}
