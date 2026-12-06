package com.bench.workloads;

import com.bench.config.ConnectionProvider;
import com.bench.plan.SqlWorkloadConfig;

import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;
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
                Map<String, Long> variables = new HashMap<>();
                for (SqlWorkloadConfig.Statement definition : config.getStatements()) {
                    try (PreparedStatement statement = connection.prepareStatement(definition.getSql())) {
                        if (config.getQueryTimeoutSeconds() > 0) statement.setQueryTimeout(config.getQueryTimeoutSeconds());
                        int index = 1;
                        for (SqlWorkloadConfig.Parameter parameter : definition.getParameters()) {
                            bind(statement, index++, parameter, variables);
                        }
                        boolean result = statement.execute();
                        Long expectedUpdateCount = definition.getExpectedUpdateCount();
                        if (expectedUpdateCount != null) {
                            if (result || statement.getLargeUpdateCount() != expectedUpdateCount)
                                throw new SQLException("Statement returned an unexpected update count");
                            if (statement.getMoreResults() || statement.getLargeUpdateCount() != -1)
                                throw new SQLException("Statement returned additional results");
                            continue;
                        }
                        Long expectedRowCount = definition.getExpectedRowCount();
                        if (expectedRowCount != null) {
                            if (!result) throw new SQLException("Statement did not return a result set");
                            try (ResultSet rows = statement.getResultSet()) {
                                if (rows == null) throw new SQLException("Driver returned no result set");
                                long count = 0;
                                while (rows.next()) {
                                    if (count == expectedRowCount)
                                        throw new SQLException("Statement returned more rows than expected");
                                    count++;
                                }
                                if (count != expectedRowCount)
                                    throw new SQLException("Statement returned fewer rows than expected");
                            }
                            if (statement.getMoreResults() || statement.getLargeUpdateCount() != -1)
                                throw new SQLException("Statement returned additional results");
                            continue;
                        }
                        SqlWorkloadConfig.Capture capture = definition.getCapture();
                        if (capture != null && !result)
                            throw new SQLException("Captured statement did not return a result set");
                        while (true) {
                            if (result) {
                                try (ResultSet rows = statement.getResultSet()) {
                                    if (rows == null) throw new SQLException("Driver returned no result set");
                                    if (capture != null) {
                                        if (!rows.next()) throw new SQLException("Captured query returned no rows");
                                        BigDecimal value = rows.getBigDecimal(capture.getColumn());
                                        if (value == null) throw new SQLException("Captured value is NULL");
                                        long captured;
                                        try {
                                            captured = value.longValueExact();
                                        } catch (ArithmeticException e) {
                                            throw new SQLException("Captured value is not a signed 64-bit integer", e);
                                        }
                                        if (rows.next()) throw new SQLException("Captured query returned multiple rows");
                                        variables.put(capture.getVariable(), captured);
                                        capture = null;
                                    } else {
                                        while (rows.next()) {
                                            // Consume results so latency covers retrieval.
                                        }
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

    private void bind(PreparedStatement statement, int index, SqlWorkloadConfig.Parameter parameter,
                      Map<String, Long> variables) throws SQLException {
        switch (parameter.getType()) {
            case STRING: statement.setString(index, (String) parameter.getValue()); break;
            case LONG: statement.setLong(index, (Long) parameter.getValue()); break;
            case LONG_UNIFORM:
                SqlWorkloadConfig.LongRange range = (SqlWorkloadConfig.LongRange) parameter.getValue();
                statement.setLong(index, uniformLong(range.getMin(), range.getMax()));
                break;
            case LONG_VARIABLE:
                Long captured = variables.get((String) parameter.getValue());
                if (captured == null) throw new SQLException("Captured variable is unavailable");
                statement.setLong(index, captured);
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
