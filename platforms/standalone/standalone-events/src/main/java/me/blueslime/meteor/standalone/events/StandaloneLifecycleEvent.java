package me.blueslime.meteor.standalone.events;

import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.platforms.api.*;
import java.time.Instant;
import java.util.Objects;

/** Host composition state, distinct from the underlying PlatformRuntime's core state. */
public record StandaloneLifecycleEvent(
    PlatformDescriptor descriptor,
    PlatformState previous,
    PlatformState current,
    Instant occurredAt
)
    implements Event {
    public StandaloneLifecycleEvent {
        Objects.requireNonNull(descriptor);
        Objects.requireNonNull(previous);
        Objects.requireNonNull(current);
        Objects.requireNonNull(occurredAt);
        if (previous == current) {
            throw new IllegalArgumentException("Unchanged host state");
        }
    }
}
