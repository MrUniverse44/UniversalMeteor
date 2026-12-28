package me.blueslime.meteor.proxy.common;

import me.blueslime.meteor.core.events.Event;
import java.util.Objects;

/**
 * Registry lifecycle notification, exact native name preserved. No address, live proxy handle or
 * player data.
 */
public record ProxyBackendEvent(
    String name,
    boolean registered
) implements Event {
    public ProxyBackendEvent {
        if (Objects.requireNonNull(name).isBlank()) {
            throw new IllegalArgumentException("Backend name blank");
        }
    }
}
