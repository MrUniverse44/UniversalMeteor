package me.blueslime.meteor.bukkit.core;

import me.blueslime.meteor.core.events.Event;
import java.util.Objects;

/** Neutral notification of a native plugin lifecycle event, no native handles. */
public record BukkitPluginEvent(
    String name,
    String version,
    boolean enabled
) implements Event {
    public BukkitPluginEvent {
        Objects.requireNonNull(name);
        Objects.requireNonNull(version);
    }
}
