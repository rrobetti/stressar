package com.bench.plan;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Trusted SQL statements and JDBC parameter definitions for one transaction.
 */
public final class SqlWorkloadConfig {
    public enum ParameterType { STRING, LONG, LONG_UNIFORM, LONG_VARIABLE, DECIMAL, BOOLEAN, NULL }

    public static final class Capture {
        private final String variable;
        private final int column;

        private Capture(String variable, int column) {
            this.variable = variable;
            this.column = column;
        }

        public String getVariable() { return variable; }
        public int getColumn() { return column; }
    }

    public static final class LongRange {
        private final long min;
        private final long max;

        private LongRange(long min, long max) {
            this.min = min;
            this.max = max;
        }

        public long getMin() { return min; }
        public long getMax() { return max; }
    }

    public static final class Parameter {
        private final ParameterType type;
        private final Object value;

        private Parameter(ParameterType type, Object value) {
            this.type = type;
            this.value = value;
        }

        public ParameterType getType() { return type; }
        public Object getValue() { return value; }
    }

    public static final class Statement {
        private final String name;
        private final String sql;
        private final List<Parameter> parameters;
        private final Capture capture;
        private final Long expectedUpdateCount;
        private final Long expectedRowCount;

        private Statement(String name, String sql, List<Parameter> parameters, Capture capture,
                          Long expectedUpdateCount, Long expectedRowCount) {
            this.name = name;
            this.sql = sql;
            this.parameters = Collections.unmodifiableList(parameters);
            this.capture = capture;
            this.expectedUpdateCount = expectedUpdateCount;
            this.expectedRowCount = expectedRowCount;
        }

        public String getName() { return name; }
        public String getSql() { return sql; }
        public List<Parameter> getParameters() { return parameters; }
        public Capture getCapture() { return capture; }
        public Long getExpectedUpdateCount() { return expectedUpdateCount; }
        public Long getExpectedRowCount() { return expectedRowCount; }
    }

    private final String name;
    private final int queryTimeoutSeconds;
    private final List<Statement> statements;

    private SqlWorkloadConfig(String name, int queryTimeoutSeconds, List<Statement> statements) {
        this.name = name;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
        this.statements = Collections.unmodifiableList(statements);
    }

    public String getName() { return name; }
    public int getQueryTimeoutSeconds() { return queryTimeoutSeconds; }
    public List<Statement> getStatements() { return statements; }

    public static SqlWorkloadConfig parse(Object input) {
        Map<?, ?> root = map(input, "workload.sql");
        keys(root, "workload.sql", "schemaVersion", "name", "queryTimeoutSeconds", "statements");
        if (root.containsKey("schemaVersion") && integer(root.get("schemaVersion"), "schemaVersion") != 1)
            throw new IllegalArgumentException("Unsupported schemaVersion; expected 1");
        String name = label(root.get("name"), "workload.sql.name", 120);
        int timeout = 0;
        if (root.containsKey("queryTimeoutSeconds")) {
            long value = integer(root.get("queryTimeoutSeconds"), "workload.sql.queryTimeoutSeconds");
            if (value < 1 || value > 86400) throw new IllegalArgumentException("queryTimeoutSeconds must be between 1 and 86400");
            timeout = (int) value;
        }
        Object rawStatements = root.get("statements");
        if (!(rawStatements instanceof List<?>) || ((List<?>) rawStatements).isEmpty()
                || ((List<?>) rawStatements).size() > 100) {
            throw new IllegalArgumentException("workload.sql.statements must contain 1 to 100 statements");
        }
        List<Statement> statements = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<String> variables = new HashSet<>();
        for (Object raw : (List<?>) rawStatements) {
            Map<?, ?> statement = map(raw, "statement");
            keys(statement, "statement", "name", "sql", "parameters", "capture", "expectedUpdateCount", "expectedRowCount");
            String statementName = label(statement.get("name"), "statement.name", 120);
            if (!names.add(statementName)) throw new IllegalArgumentException("Duplicate statement name: " + statementName);
            String sql = text(statement.get("sql"), "statement.sql", 65536);
            Object rawParameters = statement.containsKey("parameters") ? statement.get("parameters") : Collections.emptyList();
            if (!(rawParameters instanceof List<?>) || ((List<?>) rawParameters).size() > 256) {
                throw new IllegalArgumentException("statement.parameters must be a list of at most 256 parameters");
            }
            List<Parameter> parameters = new ArrayList<>();
            for (Object rawParameter : (List<?>) rawParameters) {
                Parameter parameter = parameter(rawParameter);
                if (parameter.getType() == ParameterType.LONG_VARIABLE && !variables.contains(parameter.getValue()))
                    throw new IllegalArgumentException("LONG_VARIABLE must reference an earlier captured variable");
                parameters.add(parameter);
            }
            Capture capture = null;
            if (statement.containsKey("capture")) {
                Map<?, ?> rawCapture = map(statement.get("capture"), "statement.capture");
                keys(rawCapture, "statement.capture", "variable", "column");
                String variable = variableName(rawCapture.get("variable"));
                long column = integer(rawCapture.get("column"), "capture.column");
                if (column < 1 || column > 1000) throw new IllegalArgumentException("capture.column must be between 1 and 1000");
                if (!variables.add(variable)) throw new IllegalArgumentException("Duplicate captured variable");
                capture = new Capture(variable, (int) column);
            }
            Long expectedUpdateCount = null;
            if (statement.containsKey("expectedUpdateCount")) {
                long count = integer(statement.get("expectedUpdateCount"), "statement.expectedUpdateCount");
                if (count < 0)
                    throw new IllegalArgumentException("statement.expectedUpdateCount must be non-negative");
                expectedUpdateCount = count;
                if (capture != null)
                    throw new IllegalArgumentException("A statement cannot capture a result and expect an update count");
            }
            Long expectedRowCount = null;
            if (statement.containsKey("expectedRowCount")) {
                long count = integer(statement.get("expectedRowCount"), "statement.expectedRowCount");
                if (count < 0)
                    throw new IllegalArgumentException("statement.expectedRowCount must be non-negative");
                if (capture != null || expectedUpdateCount != null)
                    throw new IllegalArgumentException("A statement cannot combine expectedRowCount with capture or expectedUpdateCount");
                expectedRowCount = count;
            }
            statements.add(new Statement(statementName, sql, parameters, capture, expectedUpdateCount, expectedRowCount));
        }
        return new SqlWorkloadConfig(name, timeout, statements);
    }

    private static Parameter parameter(Object input) {
        Map<?, ?> parameter = map(input, "parameter");
        keys(parameter, "parameter", "type", "value", "min", "max", "name");
        String typeName = label(parameter.get("type"), "parameter.type", 20);
        ParameterType type;
        try {
            type = ParameterType.valueOf(typeName);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unsupported SQL parameter type: " + typeName, e);
        }
        if (type == ParameterType.LONG_VARIABLE) {
            if (parameter.containsKey("value") || parameter.containsKey("min") || parameter.containsKey("max"))
                throw new IllegalArgumentException("LONG_VARIABLE accepts only name");
            return new Parameter(type, variableName(parameter.get("name")));
        }
        if (parameter.containsKey("name"))
            throw new IllegalArgumentException("Only LONG_VARIABLE accepts name");
        if (type == ParameterType.LONG_UNIFORM) {
            if (parameter.containsKey("value"))
                throw new IllegalArgumentException("LONG_UNIFORM accepts min and max, not value");
            long min = integer(parameter.get("min"), "LONG_UNIFORM min");
            long max = integer(parameter.get("max"), "LONG_UNIFORM max");
            if (min > max) throw new IllegalArgumentException("LONG_UNIFORM min must not exceed max");
            return new Parameter(type, new LongRange(min, max));
        }
        if (parameter.containsKey("min") || parameter.containsKey("max"))
            throw new IllegalArgumentException("Only LONG_UNIFORM accepts min and max");
        Object raw = parameter.get("value");
        Object value;
        switch (type) {
            case STRING:
                if (!(raw instanceof String) || ((String) raw).length() > 65536)
                    throw new IllegalArgumentException("STRING parameter value must be a string of at most 65536 characters");
                value = raw;
                break;
            case LONG:
                value = integer(raw, "LONG parameter value");
                break;
            case DECIMAL:
                if (!(raw instanceof String) || ((String) raw).length() > 128)
                    throw new IllegalArgumentException("DECIMAL parameter value must be a decimal string");
                try {
                    BigDecimal decimal = new BigDecimal((String) raw);
                    if (decimal.precision() > 128 || decimal.scale() < -128 || decimal.scale() > 128)
                        throw new IllegalArgumentException("DECIMAL parameter precision and scale exceed supported limits");
                    value = decimal;
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("Invalid DECIMAL parameter value", e);
                }
                break;
            case BOOLEAN:
                if (!(raw instanceof Boolean)) throw new IllegalArgumentException("BOOLEAN parameter value must be a boolean");
                value = raw;
                break;
            case NULL:
                if (parameter.containsKey("value") && raw != null)
                    throw new IllegalArgumentException("NULL parameter must not have a non-null value");
                value = null;
                break;
            default:
                throw new IllegalStateException("Unhandled parameter type");
        }
        return new Parameter(type, value);
    }

    private static Map<?, ?> map(Object value, String location) {
        if (!(value instanceof Map<?, ?>)) throw new IllegalArgumentException(location + " must be a mapping");
        return (Map<?, ?>) value;
    }

    private static void keys(Map<?, ?> value, String location, String... allowed) {
        Set<String> valid = new HashSet<>(Arrays.asList(allowed));
        for (Object key : value.keySet()) {
            if (!(key instanceof String) || !valid.contains(key))
                throw new IllegalArgumentException(location + " contains an unsupported field");
        }
    }

    private static String text(Object value, String location, int maxLength) {
        if (!(value instanceof String) || ((String) value).trim().isEmpty() || ((String) value).length() > maxLength)
            throw new IllegalArgumentException(location + " must be a non-empty string of at most " + maxLength + " characters");
        return (String) value;
    }

    private static String label(Object value, String location, int maxLength) {
        String label = text(value, location, maxLength);
        if (label.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException(location + " must not contain control characters");
        return label;
    }

    private static String variableName(Object value) {
        String name = label(value, "variable name", 64);
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*"))
            throw new IllegalArgumentException("Variable names must be simple identifiers");
        return name;
    }

    private static long integer(Object value, String location) {
        if (!(value instanceof Number) || value instanceof Float || value instanceof Double || value instanceof BigDecimal)
            throw new IllegalArgumentException(location + " must be an integer");
        try {
            return new BigDecimal(value.toString()).longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            throw new IllegalArgumentException(location + " must be a supported integer", e);
        }
    }
}
