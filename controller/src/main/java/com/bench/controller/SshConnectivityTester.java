package com.bench.controller;

import org.springframework.http.HttpStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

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
        run(machine, "/bin/true", false);
    }

    Map<String, String> discover(MachineController.Machine machine) {
        String command = "/bin/sh -c '" + MachineDiscovery.SCRIPT.replace("'", "'\\''") + "'";
        return MachineDiscovery.parse(run(machine, command, true));
    }

    MachinePrivileges.Status checkPrivileges(MachineController.Machine machine) {
        String command = "/bin/sh -c '" + MachinePrivileges.SCRIPT.replace("'", "'\\''") + "'";
        return MachinePrivileges.parse(run(machine, command, true));
    }

    private String run(MachineController.Machine machine, String command, boolean captureOutput) {
        if (!machine.host().matches(MachineController.HOST_PATTERN)
                || !machine.sshUsername().matches(MachineController.USER_PATTERN)
                || machine.sshPort() < 1 || machine.sshPort() > 65535) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid SSH target");
        }
        if (!slots.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "Too many SSH checks are running");
        }
        Process process = null;
        FutureTask<byte[]> output = null;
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
                    "--", machine.host(), command)
                    .redirectOutput(captureOutput ? ProcessBuilder.Redirect.PIPE : ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start();
            process.getOutputStream().close();
            long deadline = System.nanoTime() + timeout.toNanos();
            if (captureOutput) {
                Process running = process;
                output = new FutureTask<>(() -> running.getInputStream().readNBytes(65537));
                Thread.ofVirtual().start(output);
            }
            if (!process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "SSH check timed out");
            }
            if (process.exitValue() != 0) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                        "SSH operation failed; verify network access, known host key and controller SSH identity");
            }
            if (output != null) {
                byte[] bytes = output.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
                if (bytes.length > 65536) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "SSH response too large");
                }
                try {
                    return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                } catch (CharacterCodingException e) {
                    throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid SSH response encoding", e);
                }
            }
            return "";
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Unable to start SSH client", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SSH check interrupted", e);
        } catch (TimeoutException e) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "SSH response timed out", e);
        } catch (ExecutionException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Unable to read SSH response", e);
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
            if (output != null && !output.isDone()) {
                output.cancel(true);
                try {
                    process.getInputStream().close();
                } catch (IOException e) {
                    logger.warn("Unable to close SSH output stream", e);
                }
            }
            slots.release();
        }
    }
}
