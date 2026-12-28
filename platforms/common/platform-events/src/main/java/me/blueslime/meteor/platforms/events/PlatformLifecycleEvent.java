package me.blueslime.meteor.platforms.events;

import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.platforms.api.*;
import java.time.Instant;
import java.util.Objects;

/** Notification after the runtime has committed its state. Never a cancellable native event. */
public record PlatformLifecycleEvent(
    PlatformDescriptor platform,
    PlatformState previous,
    PlatformState current,
    Instant occurredAt
)
    implements Event {
    public PlatformLifecycleEvent {
        Objects.requireNonNull(platform);
        Objects.requireNonNull(previous);
        Objects.requireNonNull(current);
        Objects.requireNonNull(occurredAt);
        if (previous == current) {
            throw new IllegalArgumentException("State did not change");
        }
    }
}
