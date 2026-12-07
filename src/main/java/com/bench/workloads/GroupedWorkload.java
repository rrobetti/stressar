package com.bench.workloads;

import java.sql.SQLException;
import java.util.function.Consumer;

/**
 * A workload that identifies the group selected for an operation.
 */
public interface GroupedWorkload {
    void execute(Consumer<String> selectedGroup) throws SQLException;
}
