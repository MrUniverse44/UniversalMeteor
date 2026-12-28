package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable point-in-time state in planned startup order. Causes retain their original objects. */
public record LifecycleSnapshot(
    MeteorIdentity identity,
    LifecycleState state,
    Map<NamespacedKey, LifecycleState> components,
    List<LifecycleFailure> failures
) {
    public LifecycleSnapshot {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(state, "state");
        var ordered = new LinkedHashMap<NamespacedKey, LifecycleState>();
        components.forEach(
            (id, status) -> ordered.put(Objects.requireNonNull(id), Objects.requireNonNull(status))
        );
        components = Collections.unmodifiableMap(ordered);
        failures = List.copyOf(failures);
    }
}
