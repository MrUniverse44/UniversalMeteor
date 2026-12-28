package me.blueslime.meteor.container.api;

import java.util.Objects;

public record ServiceBinding<T>(
    ServiceKey<T> key,
    T value,
    RegistrationOptions options
) {
    public ServiceBinding {
        Objects.requireNonNull(key, "key");
        value = key.cast(value);
        Objects.requireNonNull(options, "options");
    }

    public static <T> ServiceBinding<T> of(ServiceKey<T> key, T value) {
        return new ServiceBinding<>(key, value, RegistrationOptions.DEFAULT);
    }
}
