package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MachineSchemaMigrationTest {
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
    }
}
