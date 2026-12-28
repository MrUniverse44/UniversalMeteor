package me.blueslime.meteor.platforms.api;

/** Shared contract with no server-native objects or static singleton. */
public interface Platform {
    PlatformDescriptor descriptor();

    PlatformCapabilities capabilities();

    me.blueslime.meteor.platforms.api.scheduler.PlatformScheduler scheduler();

    default <T> java.util.Optional<T> capability(CapabilityKey<T> key) {
        return capabilities().find(key);
    }
}
