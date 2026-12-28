package me.blueslime.meteor.configuration.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.Event;
import java.util.Objects;

/** No raw configuration or extension-owned models in the event payload. */
public record ConfigurationChanged(
    NamespacedKey id,
    long revision,
    Operation operation
)
    implements Event {
    public enum Operation {
        INITIALIZE,
        RELOAD,
        REPLACE
    }

    public ConfigurationChanged {
        Objects.requireNonNull(id);
        Objects.requireNonNull(operation);
        if (revision < 1) {
            throw new IllegalArgumentException("Invalid revision");
        }
    }
}
