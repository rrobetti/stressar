package com.bench.workloads;

import com.bench.cli.ConfigLoader;
import com.bench.cli.OverloadCommand;
import com.bench.cli.RunCommand;
import com.bench.cli.SweepCommand;
import com.bench.config.BenchmarkConfig;
import com.bench.config.ConnectionProvider;
import com.bench.plan.PortableSqlWorkload;
import com.google.gson.JsonParser;
import org.h2.jdbcx.JdbcDataSource;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import picocli.CommandLine;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class SqlWorkloadTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private BenchmarkConfig config(String yaml) throws Exception {
        java.nio.file.Path file = temp.newFile().toPath();
        Files.write(file, yaml.getBytes(StandardCharsets.UTF_8));
        return ConfigLoader.loadFromYaml(file.toString());
    }

    private ConnectionProvider provider(String url) {
        JdbcDataSource source = new JdbcDataSource();
        source.setURL(url);
        source.setUser("sa");
        return new ConnectionProvider() {
            public Connection getConnection() throws SQLException { return source.getConnection(); }
            public DataSource getDataSource() { return source; }
            public String getModeName() { return "test"; }
            public int getPoolSize() { return 1; }
            public void close() {}
        };
    }

    @Test
    public void executesPreparedStatementsAndCommitsAsOneOperation() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        String yaml = "workload:\n"
                + "  type: CUSTOM_SQL\n"
                + "  sql:\n"
                + "    schemaVersion: 1\n"
                + "    name: custom transaction\n"
                + "    queryTimeoutSeconds: 2\n"
                + "    statements:\n"
                + "      - name: insert\n"
                + "        sql: INSERT INTO entries VALUES (?, ?, ?, ?, ?)\n"
                + "        parameters:\n"
                + "          - {type: LONG, value: 7}\n"
                + "          - {type: STRING, value: \"O'Reilly\"}\n"
                + "          - {type: DECIMAL, value: '12.30'}\n"
                + "          - {type: BOOLEAN, value: true}\n"
                + "          - {type: 'NULL'}\n"
                + "      - name: read\n"
                + "        sql: SELECT * FROM entries WHERE id = ?\n"
                + "        parameters:\n"
                + "          - {type: LONG, value: 7}\n";
        ConnectionProvider provider = provider(url);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE entries (id BIGINT, name VARCHAR(100), amount DECIMAL(8,2), active BOOLEAN, note VARCHAR(20))");
            BenchmarkConfig config = config(yaml);
            assertThrows(IllegalArgumentException.class, () -> WorkloadFactory.createWorkload(provider, config));
            config.setCustomSqlApproved(true);
            Workload workload = WorkloadFactory.createWorkload(provider, config);
            assertEquals("custom transaction", workload.getName());
            workload.execute();
            try (ResultSet rs = anchor.createStatement().executeQuery("SELECT * FROM entries")) {
                assertTrue(rs.next());
                assertEquals(7, rs.getLong(1));
                assertEquals("O'Reilly", rs.getString(2));
                assertEquals("12.30", rs.getBigDecimal(3).toPlainString());
                assertTrue(rs.getBoolean(4));
                assertEquals(null, rs.getString(5));
            }
        }
    }

    @Test
    public void rollsBackEarlierStatementsWhenLaterStatementFails() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        String yaml = "workload:\n"
                + "  type: CUSTOM_SQL\n"
                + "  sql:\n"
                + "    name: rollback test\n"
                + "    statements:\n"
                + "      - {name: update, sql: 'UPDATE entries SET id = 2'}\n"
                + "      - {name: fail, sql: 'INSERT INTO missing_table VALUES (1)'}\n";
        ConnectionProvider provider = provider(url);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE entries (id BIGINT)");
            anchor.createStatement().execute("INSERT INTO entries VALUES (1)");
            BenchmarkConfig config = config(yaml);
            config.setCustomSqlApproved(true);
            Workload workload = WorkloadFactory.createWorkload(provider, config);
            assertThrows(SQLException.class, workload::execute);
            try (ResultSet rs = anchor.createStatement().executeQuery("SELECT id FROM entries")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }

    @Test
    public void validatesUpdateCountsAndRollsBackOnMismatchOrResultSet() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        String prefix = "workload:\n  type: CUSTOM_SQL\n  sql:\n    name: counts\n    statements:\n"
                + "      - {name: update, sql: 'UPDATE entries SET id = 2', expectedUpdateCount: 1}\n";
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE entries (id BIGINT)");
            anchor.createStatement().execute("INSERT INTO entries VALUES (1)");
            for (String statement : new String[] {
                    "      - {name: check, sql: 'UPDATE entries SET id = 3 WHERE id = 99', expectedUpdateCount: 1}\n",
                    "      - {name: check, sql: 'SELECT id FROM entries', expectedUpdateCount: 1}\n"
            }) {
                BenchmarkConfig config = config(prefix + statement);
                config.setCustomSqlApproved(true);
                assertThrows(SQLException.class, () -> WorkloadFactory.createWorkload(provider, config).execute());
                try (ResultSet rs = anchor.createStatement().executeQuery("SELECT id FROM entries")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }
            }
            BenchmarkConfig config = config(prefix
                    + "      - {name: absent, sql: 'UPDATE entries SET id = 3 WHERE id = 99', expectedUpdateCount: 0}\n");
            config.setCustomSqlApproved(true);
            WorkloadFactory.createWorkload(provider, config).execute();
            try (ResultSet rs = anchor.createStatement().executeQuery("SELECT id FROM entries")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
            }
        }
    }

    @Test
    public void validatesResultRowCountsAndRollsBackOnMismatchOrUpdate() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        String prefix = "workload:\n  type: CUSTOM_SQL\n  sql:\n    name: counts\n    statements:\n"
                + "      - {name: update, sql: 'UPDATE entries SET id = 2'}\n";
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE entries (id BIGINT)");
            anchor.createStatement().execute("INSERT INTO entries VALUES (1), (10)");
            for (String statement : new String[] {
                    "      - {name: check, sql: 'SELECT id FROM entries', expectedRowCount: 1}\n",
                    "      - {name: check, sql: 'SELECT id FROM entries', expectedRowCount: 3}\n",
                    "      - {name: check, sql: 'UPDATE entries SET id = 3', expectedRowCount: 1}\n"
            }) {
                BenchmarkConfig config = config(prefix + statement);
                config.setCustomSqlApproved(true);
                assertThrows(SQLException.class, () -> WorkloadFactory.createWorkload(provider, config).execute());
                try (ResultSet rs = anchor.createStatement().executeQuery("SELECT SUM(id) FROM entries")) {
                    assertTrue(rs.next());
                    assertEquals(11, rs.getInt(1));
                }
            }
            BenchmarkConfig config = config(prefix
                    + "      - {name: two, sql: 'SELECT id FROM entries', expectedRowCount: 2}\n"
                    + "      - {name: none, sql: 'SELECT id FROM entries WHERE id = 99', expectedRowCount: 0}\n");
            config.setCustomSqlApproved(true);
            WorkloadFactory.createWorkload(provider, config).execute();
            try (ResultSet rs = anchor.createStatement().executeQuery("SELECT SUM(id) FROM entries")) {
                assertTrue(rs.next());
                assertEquals(4, rs.getInt(1));
            }
        }
    }

    @Test
    public void additionalJdbcResultsFailUpdateCountValidation() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider delegate = provider(url);
        AtomicBoolean extraResultIsRows = new AtomicBoolean();
        ConnectionProvider extraResult = new ConnectionProvider() {
            public Connection getConnection() throws SQLException {
                Connection connection = delegate.getConnection();
                return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(),
                        new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                            try {
                                Object result = method.invoke(connection, args);
                                if (method.getName().equals("prepareStatement") && result instanceof PreparedStatement) {
                                    PreparedStatement statement = (PreparedStatement) result;
                                    boolean[] advanced = {false};
                                    return Proxy.newProxyInstance(PreparedStatement.class.getClassLoader(),
                                            new Class<?>[] {PreparedStatement.class}, (p, m, a) -> {
                                                if (m.getName().equals("getMoreResults") && m.getParameterCount() == 0) {
                                                    advanced[0] = true;
                                                    return extraResultIsRows.get();
                                                }
                                                if (advanced[0] && m.getName().equals("getLargeUpdateCount")) return 1L;
                                                try {
                                                    return m.invoke(statement, a);
                                                } catch (InvocationTargetException e) {
                                                    throw e.getCause();
                                                }
                                            });
                                }
                                return result;
                            } catch (InvocationTargetException e) {
                                throw e.getCause();
                            }
                        });
            }
            public DataSource getDataSource() { return delegate.getDataSource(); }
            public String getModeName() { return "test"; }
            public int getPoolSize() { return 1; }
            public void close() {}
        };
        try (Connection anchor = delegate.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE entries (id BIGINT)");
            anchor.createStatement().execute("INSERT INTO entries VALUES (1)");
            BenchmarkConfig config = config("workload:\n  type: CUSTOM_SQL\n  sql:\n    name: counts\n"
                    + "    statements:\n      - {name: update, sql: 'UPDATE entries SET id = 2', expectedUpdateCount: 1}\n");
            config.setCustomSqlApproved(true);
            for (boolean resultSet : new boolean[] {true, false}) {
                extraResultIsRows.set(resultSet);
                assertThrows(SQLException.class, () -> WorkloadFactory.createWorkload(extraResult, config).execute());
                try (ResultSet rs = anchor.createStatement().executeQuery("SELECT id FROM entries")) {
                    assertTrue(rs.next());
                    assertEquals(1, rs.getInt(1));
                }
            }
            BenchmarkConfig queryConfig = config("workload:\n  type: CUSTOM_SQL\n  sql:\n    name: counts\n"
                    + "    statements:\n      - {name: query, sql: 'SELECT id FROM entries', expectedRowCount: 1}\n");
            queryConfig.setCustomSqlApproved(true);
            for (boolean resultSet : new boolean[] {true, false}) {
                extraResultIsRows.set(resultSet);
                assertThrows(SQLException.class, () -> WorkloadFactory.createWorkload(extraResult, queryConfig).execute());
            }
        }
    }

    @Test
    public void rejectsMalformedOrUnsupportedDefinitionsBeforeExecution() throws Exception {
        String prefix = "workload:\n  type: CUSTOM_SQL\n  sql:\n    name: test\n    statements:\n";
        for (String invalid : new String[] {
                "      - {name: x, sql: 'UPDATE t SET x = 1', expectedUpdateCount: -1}\n",
                "      - {name: x, sql: 'UPDATE t SET x = 1', expectedUpdateCount: 1.0}\n",
                "      - {name: x, sql: 'UPDATE t SET x = 1', expectedUpdateCount: '1'}\n",
                "      - {name: x, sql: 'UPDATE t SET x = 1', expectedUpdateCount: 9223372036854775808}\n",
                "      - {name: x, sql: 'SELECT 1', expectedUpdateCount: 1, capture: {variable: id, column: 1}}\n",
                "      - {name: x, sql: 'SELECT 1', expectedRowCount: -1}\n",
                "      - {name: x, sql: 'SELECT 1', expectedRowCount: 1.0}\n",
                "      - {name: x, sql: 'SELECT 1', expectedRowCount: null}\n",
                "      - {name: x, sql: 'SELECT 1', expectedRowCount: 9223372036854775808}\n",
                "      - {name: x, sql: 'SELECT 1', expectedRowCount: 1, capture: {variable: id, column: 1}}\n",
                "      - {name: x, sql: 'SELECT 1', expectedRowCount: 1, expectedUpdateCount: 1}\n",
                "      - {name: x, sql: 'SELECT 1', ignored: true}\n",
                "      - {name: x, sql: 'SELECT 1'}\n      - {name: x, sql: 'SELECT 2'}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG, value: 1.5}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: DECIMAL, value: '1e1000'}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: UNKNOWN, value: 1}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG_UNIFORM, min: 2, max: 1}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG_UNIFORM, min: 1, max: 2, value: 1}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG_UNIFORM, min: 1.0, max: 2}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG, value: 1, min: 0}]}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG_VARIABLE, name: missing}]}\n",
                "      - {name: x, sql: 'SELECT 1', capture: {variable: x, column: 0}}\n",
                "      - {name: x, sql: 'SELECT 1', capture: {variable: x, column: 1}}\n"
                        + "      - {name: y, sql: 'SELECT 1', capture: {variable: x, column: 1}}\n",
                "      - {name: x, sql: 'SELECT ?', parameters: [{type: LONG_VARIABLE, name: x}], capture: {variable: x, column: 1}}\n"
        }) {
            assertThrows(IllegalArgumentException.class, () -> config(prefix + invalid));
        }
        assertThrows(IllegalArgumentException.class, () -> config("workload:\n  type: CUSTOM_SQL\n"));
        assertThrows(IllegalArgumentException.class, () -> config(prefix.replace("name: test", "schemaVersion: 2\n    name: test")
                + "      - {name: x, sql: 'SELECT 1'}\n"));
        assertThrows(IllegalArgumentException.class,
                () -> config("workload:\n  type: W1_READ_ONLY\n  sql: {}\n"));
        assertThrows(org.yaml.snakeyaml.error.YAMLException.class, () -> config(prefix
                + "      - name: x\n        sql: SELECT 1\n        sql: DELETE FROM entries\n"));
    }

    @Test
    public void cliRequiresApprovalBeforeCreatingOutputOrConnecting() throws Exception {
        Path file = temp.newFile("custom.yaml").toPath();
        Files.write(file, ("customSqlApproved: true\nworkload:\n  type: CUSTOM_SQL\n  sql:\n    name: test\n    statements:\n"
                + "      - {name: x, sql: 'SELECT 1'}\n").getBytes(StandardCharsets.UTF_8));
        Path output = temp.getRoot().toPath().resolve("not-created");
        for (Object command : new Object[] {new RunCommand(), new SweepCommand(), new OverloadCommand()}) {
            CommandLine cli = new CommandLine(command);
            java.io.StringWriter error = new java.io.StringWriter();
            cli.setErr(new java.io.PrintWriter(error));
            int exit = cli.execute("--config", file.toString());
            assertTrue(exit != 0);
            assertTrue(error.toString().contains("--allow-custom-sql"));
        }
        CommandLine cli = new CommandLine(new RunCommand());
        cli.setErr(new java.io.PrintWriter(new java.io.StringWriter()));
        assertTrue(cli.execute("--config", file.toString(), "--output", output.toString()) != 0);
        assertTrue(Files.notExists(output));
    }

    @Test
    public void portableSqlYamlCanBeEmbeddedInLegacyCliConfig() throws Exception {
        String portable = "{\"schemaVersion\":1,\"name\":\"portable\","
                + "\"statements\":[{\"name\":\"select\",\"sql\":\"SELECT ?\","
                + "\"parameters\":[{\"type\":\"LONG\",\"value\":9223372036854775807}]}]}";
        String yaml = PortableSqlWorkload.parse(portable).toYaml().lines()
                .map(line -> "    " + line + "\n").collect(java.util.stream.Collectors.joining());
        BenchmarkConfig config = config("workload:\n  type: CUSTOM_SQL\n  sql:\n" + yaml);
        assertEquals(Long.MAX_VALUE, config.getWorkload().getSql().getStatements().get(0)
                .getParameters().get(0).getValue());
    }

    @Test
    public void seededUniformParametersAreReproducibleAndRespectInclusiveLongRanges() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        String yaml = "workload:\n  type: CUSTOM_SQL\n  seed: 123\n  sql:\n    name: random\n"
                + "    statements:\n      - name: insert\n        sql: INSERT INTO generated (small, fixed, wide, positive) VALUES (?, ?, ?, ?)\n"
                + "        parameters:\n"
                + "          - {type: LONG_UNIFORM, min: -5, max: 5}\n"
                + "          - {type: LONG_UNIFORM, min: 7, max: 7}\n"
                + "          - {type: LONG_UNIFORM, min: -9223372036854775808, max: 9223372036854775807}\n"
                + "          - {type: LONG_UNIFORM, min: 0, max: 9223372036854775807}\n";
        BenchmarkConfig config = config(yaml);
        config.setCustomSqlApproved(true);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE generated (seq BIGINT GENERATED BY DEFAULT AS IDENTITY, small BIGINT, fixed BIGINT, wide BIGINT, positive BIGINT)");
            Workload first = WorkloadFactory.createWorkload(provider, config);
            for (int i = 0; i < 200; i++) first.execute();
            List<List<Long>> firstValues = readGenerated(anchor);
            assertEquals(200, firstValues.size());
            assertTrue(firstValues.stream().allMatch(row -> row.get(0) >= -5 && row.get(0) <= 5 && row.get(1) == 7));
            assertTrue(firstValues.stream().anyMatch(row -> row.get(0) == -5));
            assertTrue(firstValues.stream().anyMatch(row -> row.get(0) == 5));
            assertTrue(firstValues.stream().anyMatch(row -> row.get(2) < 0));
            assertTrue(firstValues.stream().anyMatch(row -> row.get(2) > 0));
            assertTrue(firstValues.stream().allMatch(row -> row.get(3) >= 0));
            assertTrue(firstValues.stream().anyMatch(row -> row.get(3) > 1_000_000_000_000L));
            anchor.createStatement().execute("DELETE FROM generated");
            Workload second = WorkloadFactory.createWorkload(provider, config);
            for (int i = 0; i < 200; i++) second.execute();
            assertEquals(firstValues, readGenerated(anchor));
        }
    }

    private List<List<Long>> readGenerated(Connection connection) throws SQLException {
        List<List<Long>> rows = new ArrayList<>();
        try (java.sql.Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT small, fixed, wide, positive FROM generated ORDER BY seq")) {
            while (result.next()) rows.add(java.util.Arrays.asList(result.getLong(1), result.getLong(2), result.getLong(3), result.getLong(4)));
        }
        return rows;
    }

    @Test
    public void uniformParametersAreSafeAcrossConcurrentOperations() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        BenchmarkConfig config = config("workload:\n  type: CUSTOM_SQL\n  seed: 42\n  sql:\n"
                + "    name: concurrent\n    statements:\n      - name: capture\n"
                + "        sql: SELECT ?\n"
                + "        parameters: [{type: LONG_UNIFORM, min: 1, max: 10}]\n"
                + "        capture: {variable: chosen, column: 1}\n"
                + "      - name: insert\n        sql: INSERT INTO generated VALUES (?, ?)\n"
                + "        parameters: [{type: LONG_VARIABLE, name: chosen}, {type: LONG_VARIABLE, name: chosen}]\n");
        config.setCustomSqlApproved(true);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE generated (number BIGINT, copy BIGINT)");
            Workload workload = WorkloadFactory.createWorkload(provider, config);
            var executor = Executors.newFixedThreadPool(4);
            try {
                List<java.util.concurrent.Future<?>> tasks = new ArrayList<>();
                for (int i = 0; i < 4; i++) tasks.add(executor.submit(() -> {
                    for (int n = 0; n < 30; n++) workload.execute();
                    return null;
                }));
                for (var task : tasks) task.get(30, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }
            try (ResultSet rs = anchor.createStatement().executeQuery(
                    "SELECT COUNT(*), MIN(number), MAX(number), SUM(CASE WHEN number <> copy THEN 1 ELSE 0 END) FROM generated")) {
                assertTrue(rs.next());
                assertEquals(120, rs.getLong(1));
                assertTrue(rs.getLong(2) >= 1);
                assertTrue(rs.getLong(3) <= 10);
                assertEquals(0, rs.getLong(4));
            }
        }
    }

    @Test
    public void capturesAResultForLaterStatementsWithinTheTransaction() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        BenchmarkConfig config = config("workload:\n  type: CUSTOM_SQL\n  sql:\n    name: capture\n"
                + "    statements:\n      - name: lookup\n        sql: SELECT id FROM accounts WHERE id = ?\n"
                + "        parameters: [{type: LONG, value: 2}]\n        capture: {variable: id, column: 1}\n"
                + "      - name: update\n        sql: UPDATE accounts SET balance = balance + 1 WHERE id = ?\n"
                + "        parameters: [{type: LONG_VARIABLE, name: id}]\n");
        config.setCustomSqlApproved(true);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE accounts (id BIGINT, balance BIGINT)");
            anchor.createStatement().execute("INSERT INTO accounts VALUES (1, 10), (2, 20)");
            WorkloadFactory.createWorkload(provider, config).execute();
            try (ResultSet rs = anchor.createStatement().executeQuery("SELECT balance FROM accounts WHERE id = 2")) {
                assertTrue(rs.next());
                assertEquals(21, rs.getLong(1));
            }
        }
    }

    @Test
    public void invalidCaptureRollsBackEarlierWork() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE accounts (id BIGINT)");
            anchor.createStatement().execute("INSERT INTO accounts VALUES (1), (2)");
            for (String query : new String[] {
                    "SELECT id FROM accounts WHERE id = 99",
                    "SELECT id FROM accounts",
                    "SELECT CAST(NULL AS DECIMAL)",
                    "SELECT CAST(1.5 AS DECIMAL(2,1))",
                    "UPDATE accounts SET id = 4"
            }) {
                String yaml = "workload:\n  type: CUSTOM_SQL\n  sql:\n    name: invalid capture\n"
                        + "    statements:\n      - {name: update, sql: 'UPDATE accounts SET id = id + 10'}\n"
                        + "      - {name: capture, sql: '" + query + "', capture: {variable: result, column: 1}}\n";
                BenchmarkConfig config = config(yaml);
                config.setCustomSqlApproved(true);
                assertThrows(SQLException.class, () -> WorkloadFactory.createWorkload(provider, config).execute());
                try (ResultSet rs = anchor.createStatement().executeQuery("SELECT SUM(id) FROM accounts")) {
                    assertTrue(rs.next());
                    assertEquals(3, rs.getLong(1));
                }
            }
        }
    }

    @Test
    public void approvedCliRunExecutesCustomSqlThroughConnectionPool() throws Exception {
        String url = "jdbc:h2:mem:" + UUID.randomUUID().toString().replace("-", "");
        ConnectionProvider provider = provider(url);
        try (Connection anchor = provider.getConnection()) {
            anchor.createStatement().execute("CREATE TABLE counter (total BIGINT)");
            anchor.createStatement().execute("INSERT INTO counter VALUES (0)");
            Path file = temp.newFile("run.yaml").toPath();
            Files.write(file, ("database:\n  jdbcUrl: '" + url + "'\n  username: sa\n  password: ''\n"
                    + "poolSize: 1\nworkload:\n  type: CUSTOM_SQL\n  openLoop: false\n  concurrency: 1\n"
                    + "  warmupSeconds: 0\n  durationSeconds: 1\n  cooldownSeconds: 0\n"
                    + "  sql:\n    name: counter\n    statements:\n"
                    + "      - {name: increment, sql: 'UPDATE counter SET total = total + 1'}\n")
                    .getBytes(StandardCharsets.UTF_8));
            Path output = temp.getRoot().toPath().resolve("output");
            java.io.StringWriter error = new java.io.StringWriter();
            CommandLine cli = new CommandLine(new RunCommand());
            cli.setErr(new java.io.PrintWriter(error));
            int exit = cli.execute("--config", file.toString(), "--output", output.toString(), "--allow-custom-sql");
            assertEquals(error.toString(), 0, exit);
            long completed = JsonParser.parseString(new String(Files.readAllBytes(output.resolve("summary.json")),
                    StandardCharsets.UTF_8)).getAsJsonObject().get("successfulRequests").getAsLong();
            try (ResultSet rs = anchor.createStatement().executeQuery("SELECT total FROM counter")) {
                assertTrue(rs.next());
                assertTrue(completed > 0);
                assertEquals(completed, rs.getLong(1));
            }
        }
    }
}
