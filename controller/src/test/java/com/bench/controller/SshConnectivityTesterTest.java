package com.bench.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    private Path script(String body) throws Exception {
        Path script = Files.createTempFile(temp, "ssh-", ".sh");
        Files.writeString(script, "#!/bin/sh\n" + body);
        assertTrue(script.toFile().setExecutable(true));
        return script;
    }

    private MachineController.Machine machine(String host, String user, int port) {
        return new MachineController.Machine(UUID.randomUUID(), "machine", host, port, user, List.of(), List.of());
    }
}
