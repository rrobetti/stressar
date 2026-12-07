package com.bench.controller;

import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class MachineDiscovery {
    private static final List<String> FIELDS = List.of("os", "kernel", "architecture", "cpuCores",
            "totalMemoryKiB", "availableMemoryKiB", "diskTotalKiB", "diskAvailableKiB",
            "networkInterfaces", "java", "docker", "timeSynchronized");

    static final String SCRIPT = """
            LC_ALL=C
            export LC_ALL
            emit() { value="$2"; [ -n "$value" ] || value="unavailable"; printf '%s\\t%s\\n' "$1" "$value"; }
            emit os "$(sed -n 's/^PRETTY_NAME=//p' /etc/os-release 2>/dev/null | head -n 1 | tr -d '"')"
            emit kernel "$(uname -sr 2>/dev/null)"
            emit architecture "$(uname -m 2>/dev/null)"
            emit cpuCores "$(getconf _NPROCESSORS_ONLN 2>/dev/null)"
            emit totalMemoryKiB "$(awk '$1 == "MemTotal:" {print $2}' /proc/meminfo 2>/dev/null)"
            emit availableMemoryKiB "$(awk '$1 == "MemAvailable:" {print $2}' /proc/meminfo 2>/dev/null)"
            emit diskTotalKiB "$(df -Pk / 2>/dev/null | awk 'NR == 2 {print $2}')"
            emit diskAvailableKiB "$(df -Pk / 2>/dev/null | awk 'NR == 2 {print $4}')"
            emit networkInterfaces "$(ls -1 /sys/class/net 2>/dev/null | paste -sd ',' -)"
            emit java "$(if command -v java >/dev/null 2>&1; then java -version 2>&1 | grep -m 1 -E '^(openjdk|java) version "' | cut -d '"' -f2 | grep -E '^[0-9][0-9A-Za-z._+-]*$'; fi)"
            emit docker "$(if command -v docker >/dev/null 2>&1; then docker --version 2>/dev/null; fi)"
            clock="$(if command -v timedatectl >/dev/null 2>&1; then timedatectl show -p NTPSynchronized --value 2>/dev/null; fi)"
            case "$clock" in yes|no) ;; *) clock=unavailable ;; esac
            emit timeSynchronized "$clock"
            """;

    private MachineDiscovery() {}

    static Map<String, String> parse(String output) {
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : output.split("\n", -1)) {
            if (line.isEmpty()) continue;
            int separator = line.indexOf('\t');
            if (separator <= 0 || line.indexOf('\t', separator + 1) >= 0) throw invalid();
            String key = line.substring(0, separator);
            String value = line.substring(separator + 1);
            if (!FIELDS.contains(key) || value.isBlank() || value.length() > 1024
                    || value.chars().anyMatch(c -> c < 32 || c == 127)
                    || result.putIfAbsent(key, value) != null) {
                throw invalid();
            }
        }
        if (result.size() != FIELDS.size()) throw invalid();
        for (String key : List.of("cpuCores", "totalMemoryKiB", "availableMemoryKiB",
                "diskTotalKiB", "diskAvailableKiB")) {
            String value = result.get(key);
            if (!value.equals("unavailable")) {
                try {
                    if (Long.parseLong(value) < 0) throw invalid();
                } catch (NumberFormatException e) {
                    throw invalid();
                }
            }
        }
        if (!List.of("yes", "no", "unavailable").contains(result.get("timeSynchronized"))) throw invalid();
        return Map.copyOf(result);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Invalid SSH discovery response");
    }
}
