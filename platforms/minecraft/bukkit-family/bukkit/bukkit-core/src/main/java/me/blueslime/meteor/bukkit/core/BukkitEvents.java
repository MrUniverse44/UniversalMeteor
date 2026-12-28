package me.blueslime.meteor.bukkit.core;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.event.*;
import org.bukkit.event.server.*;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/** Exact listener ownership. Register/unregister only on the native lifecycle caller. */
public final class BukkitEvents {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-events");

    private BukkitEvents() {}

    public static HostFeature feature(Plugin owner) {
        Objects.requireNonNull(owner);
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                private final Listener listener = new Listener() {
                    @EventHandler(priority = EventPriority.MONITOR)
                    public void enabled(PluginEnableEvent event) {
                        emit(event.getPlugin(), true);
                    }

                    @EventHandler(priority = EventPriority.MONITOR)
                    public void disabled(PluginDisableEvent event) {
                        emit(event.getPlugin(), false);
                    }

                    private void emit(Plugin p, boolean enabled) {
                        if (!ctx.events().isClosed()) {
                            ctx.events()
                                .publish(
                                    new BukkitPluginEvent(
                                        p.getName(),
                                        p.getDescription()
                                            .getVersion(),
                                        enabled
                                    )
                                );
                        }
                    }
                };

                public void start() {
                    owner.getServer()
                        .getPluginManager()
                        .registerEvents(listener, owner);
                }

                public void quiesce() {
                    HandlerList.unregisterAll(listener);
                }

                public void close() {
                    quiesce();
                }
            }
        );
    }
}
