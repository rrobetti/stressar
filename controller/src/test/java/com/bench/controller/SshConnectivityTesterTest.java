package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class SshConnectivityTesterTest {
    @TempDir Path temp;

    @Test
    void invokesSshWithStrictHostKeysAndFixedCommand() throws Exception {
        Path capture = temp.resolve("args");
        Path executable = script("printf '%s\\n' \"$@\" > '" + capture + "'\nexit 0\n");
        SshConnectivityTester tester = new SshConnectivityTester(executable.toString(), Duration.ofSeconds(2), 1);
        tester.test(machine("example.test", "bench", 2222));
        List<String> args = Files.readAllLines(capture);
        assertTrue(args.contains("StrictHostKeyChecking=yes"));
        assertTrue(args.contains("UserKnownHostsFile=~/.ssh/known_hosts"));
        assertTrue(args.contains("BatchMode=yes"));
        assertTrue(args.contains("PasswordAuthentication=no"));
        assertTrue(args.contains("ClearAllForwardings=yes"));
        assertEquals(List.of("--", "example.test", "/bin/true"), args.subList(args.size() - 3, args.size()));
        assertTrue(args.contains("2222"));
        assertTrue(args.contains("bench"));
        assertEquals(HttpStatus.BAD_REQUEST, assertThrows(ResponseStatusException.class,
                () -> tester.test(machine("host;touch", "bench", 22))).getStatusCode());
    }

    @Test
    void failsAndTimesOutWithoutLeakingSlots() throws Exception {
        Path failure = script("exit 1\n");
        SshConnectivityTester failing = new SshConnectivityTester(failure.toString(), Duration.ofSeconds(1), 1);
        assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(ResponseStatusException.class,
                () -> failing.test(machine("host", "bench", 22))).getStatusCode());
        Path slow = script("exec sleep 5\n");
        SshConnectivityTester timed = new SshConnectivityTester(slow.toString(), Duration.ofMillis(100), 1);
        for (int i = 0; i < 2; i++) {
            assertEquals(HttpStatus.GATEWAY_TIMEOUT, assertThrows(ResponseStatusException.class,
                    () -> timed.test(machine("host", "bench", 22))).getStatusCode());
        }

    }

    @Test
    void limitsConcurrentProcesses() throws Exception {
        Path marker = temp.resolve("started");
        Path slow = script("touch '" + marker + "'\nexec sleep 5\n");
        SshConnectivityTester tester = new SshConnectivityTester(slow.toString(), Duration.ofMillis(1200), 1);
        var executor = Executors.newSingleThreadExecutor();
        try {
            var first = executor.submit(() -> assertThrows(ResponseStatusException.class,
                    () -> tester.test(machine("host", "bench", 22))));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while (!Files.exists(marker) && System.nanoTime() < deadline) Thread.sleep(5);
            assertTrue(Files.exists(marker));
            assertEquals(HttpStatus.TOO_MANY_REQUESTS, assertThrows(ResponseStatusException.class,
                    () -> tester.test(machine("host", "bench", 22))).getStatusCode());
            assertEquals(HttpStatus.GATEWAY_TIMEOUT, first.get(3, TimeUnit.SECONDS).getStatusCode());
        } finally {
            executor.shutdownNow();
        }

    }

    @Test
    void discoversLocalHostThroughFixedRemoteCommand() throws Exception {
        Path executable = script("for last do :; done\nexec /bin/sh -c \"$last\"\n");
        SshConnectivityTester tester = new SshConnectivityTester(executable.toString(), Duration.ofSeconds(5), 1);
        Map<String, String> result = tester.discover(machine("host", "bench", 22));
        assertEquals(12, result.size());
        assertTrue(Long.parseLong(result.get("cpuCores")) > 0);
        assertTrue(Long.parseLong(result.get("totalMemoryKiB")) > 0);
        assertTrue(!result.get("architecture").isBlank());
    }

    @Test
    void javaDiscoveryDoesNotReturnJavaToolOptions() throws Exception {
        Path java = temp.resolve("java");
        Files.writeString(java, "#!/bin/sh\nprintf '%s\\n' 'Picked up JAVA_TOOL_OPTIONS: -Dpassword=secret' "
                + "'openjdk version \"21.0.1\" 2023-10-17' >&2\n");
        assertTrue(java.toFile().setExecutable(true));
        Path executable = script("PATH='" + temp + "':$PATH\nexport PATH\nfor last do :; done\n"
                + "exec /bin/sh -c \"$last\"\n");
        SshConnectivityTester tester = new SshConnectivityTester(executable.toString(), Duration.ofSeconds(5), 1);
        assertEquals("21.0.1", tester.discover(machine("host", "bench", 22)).get("java"));
    }

    @Test
    void rejectsMalformedAndOversizedDiscoveryResponses() throws Exception {
        Path invalid = script("printf 'unexpected\\tvalue\\n'\n");
        SshConnectivityTester tester = new SshConnectivityTester(invalid.toString(), Duration.ofSeconds(2), 1);
        assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(ResponseStatusException.class,
                () -> tester.discover(machine("host", "bench", 22))).getStatusCode());
        Path large = script("head -c 65537 /dev/zero\n");
        SshConnectivityTester oversized = new SshConnectivityTester(large.toString(), Duration.ofSeconds(2), 1);
        assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(ResponseStatusException.class,
                () -> oversized.discover(machine("host", "bench", 22))).getStatusCode());
    }

    @Test
    void checksPrivilegesWithFixedCommandAndRejectsUnexpectedOutput() throws Exception {
        Path capture = temp.resolve("privilege-args");
        Path executable = script("printf '%s\\n' \"$@\" > '" + capture + "'\nprintf 'SUDO_TRUE_ALLOWED\\n'\n");
        SshConnectivityTester tester = new SshConnectivityTester(executable.toString(), Duration.ofSeconds(2), 1);
        assertEquals(MachinePrivileges.Status.SUDO_TRUE_ALLOWED, tester.checkPrivileges(machine("host", "bench", 22)));
        List<String> args = Files.readAllLines(capture);
        assertTrue(args.contains("StrictHostKeyChecking=yes"));
        assertTrue(args.contains("BatchMode=yes"));
        assertTrue(String.join("\n", args).contains("sudo -n /usr/bin/true"));
        assertTrue(String.join("\n", args).contains("PATH=/usr/sbin:/usr/bin:/sbin:/bin"));
        for (String invalid : List.of("", "ROOT", "ROOT\nmore\n", "ALLOWED\n")) {
            assertEquals(HttpStatus.BAD_GATEWAY, assertThrows(ResponseStatusException.class,
                    () -> MachinePrivileges.parse(invalid)).getStatusCode());
        }
        assertEquals(MachinePrivileges.Status.ROOT, MachinePrivileges.parse("ROOT\n"));
        assertEquals(MachinePrivileges.Status.SUDO_NOT_FOUND, MachinePrivileges.parse("SUDO_NOT_FOUND\n"));
        assertEquals(MachinePrivileges.Status.SUDO_TRUE_FAILED, MachinePrivileges.parse("SUDO_TRUE_FAILED\n"));
    }

    @Test
    void discoveryDeadlineIncludesReadingOutput() throws Exception {
        Path executable = script("sleep 3 &\nexit 0\n");
        SshConnectivityTester tester = new SshConnectivityTester(executable.toString(), Duration.ofMillis(200), 1);
        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
            var status = assertThrows(ResponseStatusException.class,
                    () -> tester.discover(machine("host", "bench", 22))).getStatusCode();
            assertTrue(status.equals(HttpStatus.GATEWAY_TIMEOUT) || status.equals(HttpStatus.BAD_GATEWAY));
        });
    }

    private Path script(String body) throws Exception {
        Path script = Files.createTempFile(temp, "ssh-", ".sh");
        Files.writeString(script, "#!/bin/sh\n" + body);
        assertTrue(script.toFile().setExecutable(true));
        return script;
    }

    private MachineController.Machine machine(String host, String user, int port) {
        return new MachineController.Machine(UUID.randomUUID(), "machine", host, port, user, List.of(), List.of(), 0);
    }
}
