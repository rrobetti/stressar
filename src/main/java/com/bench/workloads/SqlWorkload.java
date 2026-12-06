package com.bench.workloads;

import com.bench.config.ConnectionProvider;
import com.bench.plan.SqlWorkloadConfig;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.SplittableRandom;

/**
 * Executes a trusted, fixed sequence of prepared statements as one operation.
 */
final class SqlWorkload extends Workload {
    private final SqlWorkloadConfig config;
    private final SplittableRandom parameterRandom;

    SqlWorkload(ConnectionProvider provider, SqlWorkloadConfig config, long seed) {
        super(provider, 0, 0, 0, false, 1);
        this.config = Objects.requireNonNull(config, "CUSTOM_SQL requires workload.sql");
        this.parameterRandom = new SplittableRandom(seed);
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

    private void bind(PreparedStatement statement, int index, SqlWorkloadConfig.Parameter parameter) throws SQLException {
        switch (parameter.getType()) {
            case STRING: statement.setString(index, (String) parameter.getValue()); break;
            case LONG: statement.setLong(index, (Long) parameter.getValue()); break;
            case LONG_UNIFORM:
                SqlWorkloadConfig.LongRange range = (SqlWorkloadConfig.LongRange) parameter.getValue();
                statement.setLong(index, uniformLong(range.getMin(), range.getMax()));
                break;
            case DECIMAL: statement.setBigDecimal(index, (BigDecimal) parameter.getValue()); break;
            case BOOLEAN: statement.setBoolean(index, (Boolean) parameter.getValue()); break;
            case NULL: statement.setObject(index, null); break;
            default: throw new IllegalStateException("Unhandled parameter type");
        }
    }

    private synchronized long uniformLong(long min, long max) {
        long bound = max - min + 1;
        if (bound > 0) {
            long mask = bound - 1;
            long bits = parameterRandom.nextLong() >>> 1;
            if ((bound & mask) == 0) return min + (bits & mask);
            long value = bits % bound;
            while (bits - value + mask < 0) {
                bits = parameterRandom.nextLong() >>> 1;
                value = bits % bound;
            }
            return min + value;
        }
        // Inclusive ranges wider than Long.MAX_VALUE cannot be represented as a positive bound.
        long value;
        do {
            value = parameterRandom.nextLong();
        } while (value < min || value > max);
        return value;
    }
}
