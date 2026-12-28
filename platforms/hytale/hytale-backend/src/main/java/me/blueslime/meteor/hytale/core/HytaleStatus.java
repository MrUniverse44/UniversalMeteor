package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.universe.Universe;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.time.Instant;
import java.util.Objects;

/** Local server configuration/liveness, not a Minecraft ping or fabricated QUIC health check. */
public final class HytaleStatus implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:hytale-status");

    public record Snapshot(
        String name,
        String motd,
        int online,
        int maximum,
        boolean booted,
        boolean shuttingDown,
        Instant observedAt
    ) {}

    private final HostContext context;
    private volatile boolean active;
    private RegistrationHandle<HytaleStatus> registration;

    private HytaleStatus(HostContext context) {
        this.context = context;
    }

    public static HostFeature feature() {
        return HostFeature.of(ID, HytaleStatus::new);
    }

    public Snapshot snapshot() {
        if (!active) {
            throw new IllegalStateException("Hytale status inactive");
        }
        var server = Objects.requireNonNull(HytaleServer.get(), "Server unavailable");
        var config = server.getConfig();
        var universe = Universe.get();
        if (config == null || universe == null) {
            throw new IllegalStateException("Server configuration/universe unavailable");
        }
        return new Snapshot(
            config.getServerName(),
            config.getMotd(),
            universe.getPlayerCount(),
            config.getMaxPlayers(),
            server.isBooted(),
            server.isShuttingDown(),
            Instant.now()
        );
    }

    public void start() {
        registration = context.services().register(HytaleStatus.class, this);
        active = true;
    }

    public void quiesce() {
        active = false;
    }

    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
    }
}
