package me.blueslime.meteor.bukkit.packetevents.core;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.util.Objects;

/** Borrow the installed, initialized PacketEvents plugin. Never initialize or terminate it. */
public final class PacketEventsBridge {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-packetevents");

    private PacketEventsBridge() {}

    public static PacketEventsAPI<?> require() {
        var api = PacketEvents.getAPI();
        if (api == null || !api.isInitialized() || api.isTerminated()) {
            throw new IllegalStateException("PacketEvents must already be enabled");
        }
        return api;
    }

    public static AutoCloseable listen(PacketListenerAbstract listener) {
        var events = require().getEventManager();
        var token = events.registerListener(Objects.requireNonNull(listener));
        return () -> events.unregisterListener(token);
    }

    public static HostFeature feature() {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                public void start() {
                    require();
                }
            }
        );
    }
}
