package me.blueslime.meteor.platforms.runtime;

import me.blueslime.meteor.container.api.ServiceRegistry;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.platforms.api.Platform;

/** Per-runtime infrastructure available to lifecycle hooks, not global Implements. */
public interface PlatformServices extends Platform {
    ServiceRegistry services();

    EventBus events();
}
