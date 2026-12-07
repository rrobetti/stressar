package com.bench.controller;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

final class MachinePrivileges {
    static final String SCRIPT = """
            PATH=/usr/sbin:/usr/bin:/sbin:/bin
            export PATH
            uid="$(id -u 2>/dev/null)" || exit 1
            case "$uid" in
              0) printf 'ROOT\\n' ;;
              ''|*[!0-9]*) exit 1 ;;
              *)
                if ! command -v sudo >/dev/null 2>&1; then
                  printf 'SUDO_NOT_FOUND\\n'
                elif sudo -n /usr/bin/true >/dev/null 2>&1; then
                  printf 'SUDO_TRUE_ALLOWED\\n'
                else
                  printf 'SUDO_TRUE_FAILED\\n'
                fi
                ;;
            esac
            """;

    enum Status { ROOT, SUDO_NOT_FOUND, SUDO_TRUE_ALLOWED, SUDO_TRUE_FAILED }

    private MachinePrivileges() {}

    static Status parse(String output) {
        return switch (output) {
            case "ROOT\n" -> Status.ROOT;
            case "SUDO_NOT_FOUND\n" -> Status.SUDO_NOT_FOUND;
            case "SUDO_TRUE_ALLOWED\n" -> Status.SUDO_TRUE_ALLOWED;
            case "SUDO_TRUE_FAILED\n" -> Status.SUDO_TRUE_FAILED;
            default -> throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid SSH privilege-check response");
        };
    }
}
