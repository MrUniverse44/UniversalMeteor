package me.blueslime.meteor.platforms.runtime;

import me.blueslime.meteor.core.lifecycle.LifecycleContext;

/** Hooks execute on the runtime caller thread. Native adapters choose that thread. */
@FunctionalInterface
public interface PlatformModule {
    void start(PlatformServices services, LifecycleContext context) throws Exception;

    default void stop(PlatformServices services, LifecycleContext context) throws Exception {}
}
