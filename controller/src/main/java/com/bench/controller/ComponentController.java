package com.bench.controller;

import com.bench.controller.spi.ComponentDescriptor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/components")
class ComponentController {
    private final ComponentCatalog catalog;

    ComponentController(ComponentCatalog catalog) {
        this.catalog = catalog;
    }

    @GetMapping
    List<ComponentDescriptor> list() {
        return catalog.list();
    }
}
