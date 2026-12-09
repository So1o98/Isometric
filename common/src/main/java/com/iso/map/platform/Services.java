package com.iso.map.platform;

import java.util.ServiceLoader;

/**
 * Finds the loader-specific code (NeoForge or Fabric) at start-up. Each loader module lists its own
 * class in META-INF/services, so common code never has to know which loader it's running on.
 */
public final class Services {
    public static final Platform PLATFORM = load(Platform.class);

    private Services() {}

    public static <T> T load(Class<T> type) {
        return ServiceLoader.load(type, Services.class.getClassLoader()).findFirst()
                .orElseThrow(() -> new IllegalStateException("IsoMap: no " + type.getName() + " for this loader"));
    }
}
