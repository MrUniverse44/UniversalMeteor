package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;

/** Preserves the original cause and the exact hook/resource that failed. */
public record LifecycleFailure(
    NamespacedKey component,
    LifecyclePhase phase,
    String operation,
    Throwable cause
) {
    public LifecycleFailure {
        Objects.requireNonNull(component, "component");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(operation, "operation");
        Objects.requireNonNull(cause, "cause");
    }
}
