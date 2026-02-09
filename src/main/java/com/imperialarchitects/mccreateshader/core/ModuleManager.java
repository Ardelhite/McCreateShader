package com.imperialarchitects.mccreateshader.core;

import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages registration and lifecycle of feature modules.
 */
public class ModuleManager {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ModuleManager INSTANCE = new ModuleManager();

    private final Map<String, IModule> modules = new ConcurrentHashMap<>();
    private final Set<String> enabledModules = ConcurrentHashMap.newKeySet();
    private boolean initialized = false;

    private ModuleManager() {}

    public static ModuleManager getInstance() {
        return INSTANCE;
    }

    /**
     * Register a module. Must be called before {@link #initialize()}.
     */
    public void register(IModule module) {
        if (initialized) {
            LOGGER.warn("Attempted to register module '{}' after initialization", module.getId());
            return;
        }
        modules.put(module.getId(), module);
        LOGGER.debug("Registered module: {} ({})", module.getDisplayName(), module.getId());
    }

    /**
     * Initialize all enabled modules. Called during mod construction.
     */
    public void initialize() {
        if (initialized) {
            LOGGER.warn("ModuleManager already initialized");
            return;
        }
        initialized = true;

        LOGGER.info("Initializing {} registered modules", modules.size());
        for (IModule module : modules.values()) {
            if (module.isEnabled()) {
                try {
                    module.onEnable();
                    enabledModules.add(module.getId());
                    LOGGER.info("Enabled module: {} ({})", module.getDisplayName(), module.getId());
                } catch (Exception e) {
                    LOGGER.error("Failed to enable module: {} ({})", module.getDisplayName(), module.getId(), e);
                }
            } else {
                LOGGER.info("Module disabled by config: {} ({})", module.getDisplayName(), module.getId());
            }
        }
    }

    /**
     * Shutdown all enabled modules. Called during mod shutdown.
     */
    public void shutdown() {
        LOGGER.info("Shutting down modules");
        for (String id : enabledModules) {
            IModule module = modules.get(id);
            if (module != null) {
                try {
                    module.onDisable();
                    LOGGER.debug("Disabled module: {}", id);
                } catch (Exception e) {
                    LOGGER.error("Error disabling module: {}", id, e);
                }
            }
        }
        enabledModules.clear();
    }

    public Optional<IModule> getModule(String id) {
        return Optional.ofNullable(modules.get(id));
    }

    public boolean isModuleEnabled(String id) {
        return enabledModules.contains(id);
    }

    public Collection<IModule> getAllModules() {
        return Collections.unmodifiableCollection(modules.values());
    }
}
