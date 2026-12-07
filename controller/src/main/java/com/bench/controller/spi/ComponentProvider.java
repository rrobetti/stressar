package com.bench.controller.spi;

import java.util.List;

/**
 * Trusted provider of component catalogue metadata. This interface does not provision components.
 */
public interface ComponentProvider {
    int API_VERSION = 1;

    default int apiVersion() {
        return API_VERSION;
    }

    List<ComponentDescriptor> components();
}
