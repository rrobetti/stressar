package com.bench.workloads;

import com.bench.config.ConnectionProvider;
import com.bench.config.SqlWorkloadConfig;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;

/**
 * Executes a trusted, fixed sequence of prepared statements as one operation.
 */
final class SqlWorkload extends Workload {
    private final SqlWorkloadConfig config;

    SqlWorkload(ConnectionProvider provider, SqlWorkloadConfig config) {
        super(provider, 0, 0, 0, false, 1);
        this.config = Objects.requireNonNull(config, "CUSTOM_SQL requires workload.sql");
    }

    @Override
    public String getName() {
        return config.getName();
    }

    @Override
    public void execute() throws SQLException {
        try (Connection connection = connectionProvider.getConnection()) {
            connection.setAutoCommit(false);
            try {
                for (SqlWorkloadConfig.Statement definition : config.getStatements()) {
                    try (PreparedStatement statement = connection.prepareStatement(definition.getSql())) {
                        if (config.getQueryTimeoutSeconds() > 0) statement.setQueryTimeout(config.getQueryTimeoutSeconds());
                        int index = 1;
                        for (SqlWorkloadConfig.Parameter parameter : definition.getParameters()) {
                            bind(statement, index++, parameter);
                        }
                        boolean result = statement.execute();
                        while (true) {
                            if (result) {
                                try (ResultSet rows = statement.getResultSet()) {
                                    while (rows.next()) {
                                        // Consume results so latency covers retrieval.
                                    }
                                }
                            } else if (statement.getUpdateCount() == -1) {
                                break;
                            }
                            result = statement.getMoreResults();
                        }
                    }
                }
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            }
        }
    }

    private static void bind(PreparedStatement statement, int index, SqlWorkloadConfig.Parameter parameter) throws SQLException {
        switch (parameter.getType()) {
            case STRING: statement.setString(index, (String) parameter.getValue()); break;
            case LONG: statement.setLong(index, (Long) parameter.getValue()); break;
            case DECIMAL: statement.setBigDecimal(index, (BigDecimal) parameter.getValue()); break;
            case BOOLEAN: statement.setBoolean(index, (Boolean) parameter.getValue()); break;
            case NULL: statement.setObject(index, null); break;
            default: throw new IllegalStateException("Unhandled parameter type");
        }
    }
}
