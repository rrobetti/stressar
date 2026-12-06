package com.bench.workloads;

import com.bench.config.ConnectionProvider;
import com.bench.plan.SqlWorkloadMixConfig;

import java.sql.SQLException;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.function.Consumer;

final class SqlMixWorkload extends Workload implements GroupedWorkload, MutableSqlMix {
    private final SqlWorkload[] workloads;
    private final String[] groupNames;
    private final long[] upperBounds;
    private long totalWeight;
    private long version;
    private final SplittableRandom choiceRandom;

    SqlMixWorkload(ConnectionProvider provider, SqlWorkloadMixConfig config, long seed) {
        super(provider, seed, 0, 0, false, 1);
        Objects.requireNonNull(config, "CUSTOM_SQL_MIX requires workload.sqlGroups");
        List<SqlWorkloadMixConfig.Group> groups = config.getGroups();
        workloads = new SqlWorkload[groups.size()];
        groupNames = new String[groups.size()];
        upperBounds = new long[groups.size()];
        SplittableRandom seeds = new SplittableRandom(seed);
        choiceRandom = seeds.split();
        long cumulative = 0;
        for (int i = 0; i < groups.size(); i++) {
            SqlWorkloadMixConfig.Group group = groups.get(i);
            cumulative = Math.addExact(cumulative, group.getWeight());
            upperBounds[i] = cumulative;
            groupNames[i] = group.getName();
            workloads[i] = new SqlWorkload(provider, group.getSql(), seeds.split().nextLong());
        }
        totalWeight = config.getTotalWeight();
    }

    @Override
    public void execute() throws SQLException {
        workloads[chooseGroup()].execute();
    }

    @Override
    public void execute(Consumer<String> selectedGroup) throws SQLException {
        int group = chooseGroup();
        selectedGroup.accept(groupNames[group]);
        workloads[group].execute();
    }

    private synchronized int chooseGroup() {
        long value = choiceRandom.nextLong(totalWeight);
        int low = 0;
        int high = upperBounds.length;
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (value < upperBounds[middle]) high = middle;
            else low = middle + 1;
        }
        return low;
    }

    @Override
    public synchronized State getMix() {
        Map<String, Long> weights = new LinkedHashMap<>();
        long previous = 0;
        for (int i = 0; i < groupNames.length; i++) {
            weights.put(groupNames[i], upperBounds[i] - previous);
            previous = upperBounds[i];
        }
        return new State(version, weights);
    }

    @Override
    public synchronized State updateMix(long expectedVersion, Map<String, Long> weights) {
        if (version != expectedVersion) throw new IllegalStateException("Stale SQL mix version");
        if (weights == null || weights.size() != groupNames.length)
            throw new IllegalArgumentException("Weights must include every SQL group exactly once");
        long[] nextBounds = new long[groupNames.length];
        long total = 0;
        for (int i = 0; i < groupNames.length; i++) {
            Long weight = weights.get(groupNames[i]);
            if (weight == null || weight < 0)
                throw new IllegalArgumentException("Each SQL group weight must be non-negative");
            try {
                total = Math.addExact(total, weight);
            } catch (ArithmeticException e) {
                throw new IllegalArgumentException("SQL mix total weight exceeds the supported range", e);
            }
            nextBounds[i] = total;
        }
        if (total == 0) throw new IllegalArgumentException("At least one SQL group must have positive weight");
        long nextVersion = Math.addExact(version, 1);
        System.arraycopy(nextBounds, 0, upperBounds, 0, nextBounds.length);
        totalWeight = total;
        version = nextVersion;
        return getMix();
    }

    @Override
    public String getName() {
        return "CUSTOM_SQL_MIX";
    }
}
