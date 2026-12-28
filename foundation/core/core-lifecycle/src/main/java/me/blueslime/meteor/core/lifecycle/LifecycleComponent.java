package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;
import java.util.Set;

/** A single activation node. Dependencies identify required nodes in the same coordinator. */
public record LifecycleComponent(
    NamespacedKey id,
    Lifecycle lifecycle,
    Set<NamespacedKey> dependencies,
    LifecycleTimeouts timeouts,
    boolean parallelStart
) {
    public LifecycleComponent(
        NamespacedKey id,
        Lifecycle lifecycle,
        Set<NamespacedKey> dependencies,
        LifecycleTimeouts timeouts
    ) {
        this(id, lifecycle, dependencies, timeouts, false);
    }

    public LifecycleComponent {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(lifecycle, "lifecycle");
        dependencies = Set.copyOf(dependencies);
        Objects.requireNonNull(timeouts, "timeouts");
        if (dependencies.contains(id)) {
            throw new IllegalArgumentException("Self-dependency: " + id);
        }
    }

    public static LifecycleComponent of(
        NamespacedKey id,
        Lifecycle lifecycle,
        NamespacedKey... dependencies
    ) {
        return new LifecycleComponent(
            id,
            lifecycle,
            Set.of(dependencies),
            LifecycleTimeouts.DEFAULT
        );
    }

    public LifecycleComponent withTimeouts(LifecycleTimeouts timeouts) {
        return new LifecycleComponent(id, lifecycle, dependencies, timeouts, parallelStart);
    }

    /**
     * Opt in only for independent, thread-safe start hooks (e.g. opening a connection). They must
     * not access platform APIs with native thread affinity. Stop and resource cleanup always
     * execute on the coordinator caller after all starts have returned.
     */
    public LifecycleComponent withParallelStart() {
        return new LifecycleComponent(id, lifecycle, dependencies, timeouts, true);
    }
}
