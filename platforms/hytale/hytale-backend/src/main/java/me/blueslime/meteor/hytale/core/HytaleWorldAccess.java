package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.universe.*;
import com.hypixel.hytale.server.core.universe.world.World;
import java.util.*;
import java.util.function.Supplier;

/** Only explicit, already-dispatched world callbacks may inspect or mutate current players. */
public final class HytaleWorldAccess {
    /** Payload-free referral to a host explicitly allowlisted at construction. */
    public record Endpoint(
        String host,
        int port
    ) {
        public Endpoint {
            Objects.requireNonNull(host);
            if (host.length() > 253
                || !host.matches("[A-Za-z0-9.-]+")
                || host.startsWith(".")
                || host.endsWith(".")
                || host.contains("..")
                || port < 1
                || port > 65535) {
                throw new IllegalArgumentException("Invalid DNS/IPv4 endpoint");
            }
            host = host.toLowerCase(Locale.ROOT);
        }
    }

    public record Player(
        UUID id,
        String username
    ) {
        public Player {
            Objects.requireNonNull(id);
            Objects.requireNonNull(username);
        }
    }

    public record Snapshot(
        UUID world,
        String name,
        List<Player> players
    ) {
        public Snapshot {
            Objects.requireNonNull(world);
            Objects.requireNonNull(name);
            players = List.copyOf(players);
        }
    }

    private final Supplier<Universe> universes;
    private final Set<Endpoint> allowed;
    private final java.util.concurrent.locks.ReentrantReadWriteLock gate = new java.util.concurrent.locks.ReentrantReadWriteLock();
    private volatile boolean active;

    HytaleWorldAccess(Supplier<Universe> universes, Set<Endpoint> allowReferrals) {
        this.universes = Objects.requireNonNull(universes);
        allowed = Set.copyOf(allowReferrals);
    }

    void activate() {
        gate.writeLock().lock();
        try {
            active = true;
        } finally {
            gate.writeLock().unlock();
        }
    }

    void retire() {
        active = false; // seal before waiting for admitted calls to retire
        try {
            if (!gate.writeLock().tryLock(5, java.util.concurrent.TimeUnit.SECONDS)) {
                throw new IllegalStateException(
                    "Hytale capability still executing; retry host retirement"
                );
            }
            gate.writeLock().unlock();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(
                "Interrupted waiting for Hytale capability retirement",
                ex
            );
        }
    }

    private World currentWorld(UUID id) {
        if (!active) {
            throw new IllegalStateException("Hytale capability inactive");
        }
        var universe = Objects.requireNonNull(universes.get(), "Universe unavailable");
        var world = universe.getWorld(Objects.requireNonNull(id));
        if (world == null || !world.isAlive() || !world.isInThread()) {
            throw new IllegalStateException("A current world owner thread is required");
        }
        return world;
    }

    public Snapshot snapshot(UUID worldId) {
        gate.readLock().lock();
        try {
            World world = currentWorld(worldId);
            var players = world.getPlayerRefs().stream()
                .filter(
                    p -> p.getReference() != null
                        && worldId.equals(p.getWorldUuid())
                )
                .map(p -> new Player(p.getUuid(), p.getUsername()))
                .sorted(Comparator.comparing(Player::id))
                .toList();
            return new Snapshot(worldId, world.getName(), players);
        } finally {
            gate.readLock().unlock();
        }
    }

    private Optional<PlayerRef> currentPlayer(UUID worldId, UUID playerId) {
        var world = currentWorld(worldId);
        Objects.requireNonNull(playerId);
        return world.getPlayerRefs().stream()
            .filter(
                p -> playerId.equals(p.getUuid())
                    && worldId.equals(p.getWorldUuid())
                    && p.getReference() != null
            )
            .findFirst();
    }

    boolean messageExact(UUID world, PlayerRef player, String text) {
        Objects.requireNonNull(text);
        if (text.length() > 4096) {
            throw new IllegalArgumentException("Message too long");
        }
        gate.readLock().lock();
        try {
            if (currentPlayer(world, player.getUuid()).orElse(null) != player) {
                return false;
            }
            player.sendMessage(Message.raw(text));
            return true;
        } finally {
            gate.readLock().unlock();
        }
    }

    boolean referExact(UUID world, PlayerRef player, Endpoint destination) {
        if (!allowed.contains(Objects.requireNonNull(destination))) {
            throw new SecurityException("Referral endpoint not allowlisted");
        }
        gate.readLock().lock();
        try {
            if (currentPlayer(world, player.getUuid()).orElse(null) != player) {
                return false;
            }
            player.referToServer(destination.host(), destination.port());
            return true;
        } finally {
            gate.readLock().unlock();
        }
    }

    /** Returns false if the player is no longer resident on the requested world. */
    public boolean message(UUID world, UUID player, String text) {
        Objects.requireNonNull(text);
        if (text.length() > 4096) {
            throw new IllegalArgumentException("Message too long");
        }
        gate.readLock().lock();
        try {
            var current = currentPlayer(world, player);
            if (current.isEmpty()) {
                return false;
            }
            current.get().sendMessage(Message.raw(text));
            return true;
        } finally {
            gate.readLock().unlock();
        }
    }

    /**
     * Accepted by native API, not proof of remote connection or authentication. No client-provided
     * payload.
     */
    public boolean refer(UUID world, UUID player, Endpoint destination) {
        if (!allowed.contains(Objects.requireNonNull(destination))) {
            throw new SecurityException("Referral endpoint not allowlisted");
        }
        gate.readLock().lock();
        try {
            var current = currentPlayer(world, player);
            if (current.isEmpty()) {
                return false;
            }
            current.get().referToServer(destination.host(), destination.port());
            return true;
        } finally {
            gate.readLock().unlock();
        }
    }
}
