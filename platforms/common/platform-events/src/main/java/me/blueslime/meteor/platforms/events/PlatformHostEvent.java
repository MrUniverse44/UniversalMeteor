package me.blueslime.meteor.platforms.events;

import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.platforms.api.*;
import java.time.Instant;
import java.util.Objects;

/** Outer host state, distinct from neutral core PlatformLifecycleEvent. */
public record PlatformHostEvent(
    PlatformDescriptor descriptor,
    PlatformState previous,
    PlatformState current,
    Instant occurredAt
)
    implements Event {
    public PlatformHostEvent {
        Objects.requireNonNull(descriptor);
        Objects.requireNonNull(previous);
        Objects.requireNonNull(current);
        Objects.requireNonNull(occurredAt);
        if (previous == current) {
            throw new IllegalArgumentException("Unchanged state");
        }
    }
}
