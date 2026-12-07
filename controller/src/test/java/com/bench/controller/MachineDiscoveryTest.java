package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class MachineDiscoveryTest {
    private static final String VALID = """
            os\tUbuntu
            kernel\tLinux 6.8
            architecture\tx86_64
            cpuCores\t8
            totalMemoryKiB\t1024
            availableMemoryKiB\t512
            diskTotalKiB\t2048
            diskAvailableKiB\t1024
            networkInterfaces\teth0,lo
            java\topenjdk 21
            docker\tunavailable
            timeSynchronized\tyes
            """;

    @Test
    void acceptsCompleteResultsAndExplicitlyUnavailableFields() {
        assertEquals("unavailable", MachineDiscovery.parse(VALID).get("docker"));
    }

    @Test
    void rejectsMissingDuplicateAndInvalidValues() {
        assertThrows(ResponseStatusException.class, () -> MachineDiscovery.parse(VALID.replace("cpuCores\t8\n", "")));
        assertThrows(ResponseStatusException.class, () -> MachineDiscovery.parse(VALID + "cpuCores\t9\n"));
        assertThrows(ResponseStatusException.class, () -> MachineDiscovery.parse(VALID.replace("cpuCores\t8", "cpuCores\t-1")));
        assertThrows(ResponseStatusException.class, () -> MachineDiscovery.parse(VALID.replace("timeSynchronized\tyes", "timeSynchronized\tmaybe")));
    }
}
