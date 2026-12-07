package com.bench.controller;

import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/environments")
class AnsibleInventoryPreviewController {
    private static final Map<String, String> GROUPS = Map.of(
            "postgresql", "db",
            "open-j-proxy", "ojp",
            "pgbouncer", "pgbouncer",
            "haproxy", "haproxy",
            "stressar", "loadgen");
    private final EnvironmentController environments;
    private final MachineController machines;

    AnsibleInventoryPreviewController(EnvironmentController environments, MachineController machines) {
        this.environments = environments;
        this.machines = machines;
    }

    record InventoryHost(String ansible_host, int ansible_port, String ansible_user) {}
    record Group(Map<String, InventoryHost> hosts) {}
    record All(Map<String, Group> children) {}
    record Inventory(All all) {}
    record UnsupportedComponent(String id, String type) {}
    record Preview(Inventory inventory, List<UnsupportedComponent> unsupportedComponents, List<String> warnings) {}

    @GetMapping("/{id}/ansible-inventory-preview")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    Preview preview(@PathVariable UUID id) {
        EnvironmentController.Definition environment = environments.get(id);
        Map<UUID, MachineController.Machine> targets = new LinkedHashMap<>();
        Map<String, Map<String, InventoryHost>> groups = new LinkedHashMap<>();
        List<UnsupportedComponent> unsupported = new ArrayList<>();
        boolean hasVersions = false;
        boolean duplicateAssignment = false;
        for (EnvironmentController.Assignment assignment : environment.components()) {
            String group = GROUPS.get(assignment.type());
            if (group == null) {
                unsupported.add(new UnsupportedComponent(assignment.id(), assignment.type()));
                continue;
            }
            MachineController.Machine machine = targets.computeIfAbsent(assignment.machineId(), machines::find);
            String alias = "machine_" + machine.id().toString().replace("-", "");
            Map<String, InventoryHost> hosts = groups.computeIfAbsent(group, ignored -> new LinkedHashMap<>());
            if (hosts.putIfAbsent(alias, new InventoryHost(machine.host(), machine.sshPort(), machine.sshUsername())) != null) {
                duplicateAssignment = true;
            }
            hasVersions |= assignment.version() != null && !assignment.version().isBlank();
        }
        Map<String, Group> children = new LinkedHashMap<>();
        groups.forEach((name, hosts) -> children.put(name, new Group(hosts)));
        List<String> warnings = new ArrayList<>();
        warnings.add("Preview only: no provisioning, compatibility or SSH checks were performed; targets may change after this preview.");
        warnings.add("The control group, credentials, component configuration, links and privilege escalation are not generated.");
        warnings.add("Host-key policy, reservations and duplicate physical targets are not checked.");
        warnings.add("Review playbooks and inventory before use; existing setup and init-db tasks can modify or destroy data.");
        if (hasVersions) warnings.add("Component versions are informational and are not applied to this inventory.");
        if (duplicateAssignment) warnings.add("Multiple components of the same type on one machine collapse to one inventory host.");
        if (!unsupported.isEmpty()) warnings.add("Unsupported components are omitted from the inventory.");
        return new Preview(new Inventory(new All(children)), List.copyOf(unsupported), List.copyOf(warnings));
    }
}
