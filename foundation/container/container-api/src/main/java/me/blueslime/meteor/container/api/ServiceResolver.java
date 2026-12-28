package me.blueslime.meteor.container.api;

import java.util.Optional;

public interface ServiceResolver {
    <T> Optional<T> find(ServiceKey<T> key);

    default <T> T require(ServiceKey<T> key) {
        return find(key)
            .orElseThrow(
                () -> new ServiceResolutionException("No service registered for " + key)
            );
    }

    default <T> Optional<T> find(Class<T> type) {
        return find(ServiceKey.of(type));
    }

    default <T> Optional<T> find(Class<T> type, String identifier) {
        return find(ServiceKey.of(type, identifier));
    }

    default <T> T require(Class<T> type) {
        return require(ServiceKey.of(type));
    }

    default <T> T require(Class<T> type, String identifier) {
        return require(ServiceKey.of(type, identifier));
    }

    default <T> T fetch(Class<T> type) {
        return find(type).orElse(null);
    }

    default <T> T fetch(Class<T> type, String identifier) {
        return find(type, identifier).orElse(null);
    }
}
