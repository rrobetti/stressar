package com.bench.plan;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Weighted trusted SQL transaction definitions for one benchmark workload.
 */
public final class SqlWorkloadMixConfig {
    public static final class Group {
        private final String name;
        private final long weight;
        private final SqlWorkloadConfig sql;

        private Group(String name, long weight, SqlWorkloadConfig sql) {
            this.name = name;
            this.weight = weight;
            this.sql = sql;
        }

        public String getName() { return name; }
        public long getWeight() { return weight; }
        public SqlWorkloadConfig getSql() { return sql; }
    }

    private final List<Group> groups;
    private final long totalWeight;

    private SqlWorkloadMixConfig(List<Group> groups, long totalWeight) {
        this.groups = Collections.unmodifiableList(groups);
        this.totalWeight = totalWeight;
    }

    public List<Group> getGroups() { return groups; }
    public long getTotalWeight() { return totalWeight; }

    public static SqlWorkloadMixConfig parse(Object input) {
        if (!(input instanceof List<?>) || ((List<?>) input).isEmpty() || ((List<?>) input).size() > 100)
            throw new IllegalArgumentException("workload.sqlGroups must contain 1 to 100 groups");
        List<Group> groups = new ArrayList<>();
        Set<String> names = new HashSet<>();
        long total = 0;
        for (Object item : (List<?>) input) {
            if (!(item instanceof Map<?, ?>)) throw new IllegalArgumentException("SQL group must be a mapping");
            Map<?, ?> group = (Map<?, ?>) item;
            for (Object key : group.keySet()) {
                if (!"name".equals(key) && !"weight".equals(key) && !"sql".equals(key))
                    throw new IllegalArgumentException("SQL group contains an unsupported field");
            }
            Object nameValue = group.get("name");
            if (!(nameValue instanceof String) || ((String) nameValue).trim().isEmpty()
                    || ((String) nameValue).length() > 120 || ((String) nameValue).chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("SQL group name must be 1-120 non-control characters");
            String name = (String) nameValue;
            if (!names.add(name)) throw new IllegalArgumentException("Duplicate SQL group name");
            Object weightValue = group.get("weight");
            if (!(weightValue instanceof Number) || weightValue instanceof Float || weightValue instanceof Double
                    || weightValue instanceof BigDecimal)
                throw new IllegalArgumentException("SQL group weight must be a positive integer");
            long weight;
            try {
                weight = new BigDecimal(weightValue.toString()).longValueExact();
                if (weight < 1) throw new IllegalArgumentException("SQL group weight must be a positive integer");
                total = Math.addExact(total, weight);
            } catch (NumberFormatException | ArithmeticException e) {
                throw new IllegalArgumentException("SQL group weight or total exceeds the supported range", e);
            }
            groups.add(new Group(name, weight, SqlWorkloadConfig.parse(group.get("sql"))));
        }
        return new SqlWorkloadMixConfig(groups, total);
    }
}
