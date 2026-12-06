package com.bench.controller;

import org.springframework.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

@Service
class SshConnectivityTester {
    private static final Logger logger = LoggerFactory.getLogger(SshConnectivityTester.class);
    private final String executable;
    private final Duration timeout;
    private final Semaphore slots;

    SshConnectivityTester() {
        this("ssh", Duration.ofSeconds(15), 4);
    }

    SshConnectivityTester(String executable, Duration timeout, int maxConcurrent) {
        this.executable = executable;
        this.timeout = timeout;
        this.slots = new Semaphore(maxConcurrent);
    }

    void test(MachineController.Machine machine) {
        if (!machine.host().matches(MachineController.HOST_PATTERN)
                || !machine.sshUsername().matches(MachineController.USER_PATTERN)
                || machine.sshPort() < 1 || machine.sshPort() > 65535) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SSH target");
        }
        if (!slots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many SSH checks are running");
        }
        Process process = null;
        try {
            process = new ProcessBuilder(executable, "-F", "/dev/null", "-T",
                    "-o", "BatchMode=yes",
                    "-o", "StrictHostKeyChecking=yes",
                    "-o", "UserKnownHostsFile=~/.ssh/known_hosts",
                    "-o", "GlobalKnownHostsFile=/dev/null",
                    "-o", "PasswordAuthentication=no",
                    "-o", "KbdInteractiveAuthentication=no",
                    "-o", "ClearAllForwardings=yes",
                    "-o", "ForwardAgent=no",
                    "-o", "ConnectTimeout=8",
                    "-o", "ConnectionAttempts=1",
                    "-p", Integer.toString(machine.sshPort()),
                    "-l", machine.sshUsername(),
                    "--", machine.host(), "/bin/true")
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            process.getOutputStream().close();
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "SSH check timed out");
            }
            if (process.exitValue() != 0) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "SSH check failed; verify network access, known host key, controller SSH identity and /bin/true");
            }
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to start SSH client", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SSH check interrupted", e);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try {
                    if (!process.waitFor(1, TimeUnit.SECONDS)) {
                        logger.error("SSH process did not terminate after forced shutdown");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    logger.warn("Interrupted while waiting for SSH process to terminate");
                }
            }
            slots.release();
        }
    }
}
