package com.bench.workloads;

import java.util.Map;
import java.util.Collections;
import java.util.LinkedHashMap;

/**
 * Local, version-checked control of a SQL mix. This is not a remote control API.
 */
public interface MutableSqlMix {
    final class State {
        private final long version;
        private final Map<String, Long> weights;

        public State(long version, Map<String, Long> weights) {
            this.version = version;
            this.weights = Collections.unmodifiableMap(new LinkedHashMap<>(weights));
        }

        public long getVersion() { return version; }
        public Map<String, Long> getWeights() { return weights; }
    }

    State getMix();

    State updateMix(long expectedVersion, Map<String, Long> weights);
}
