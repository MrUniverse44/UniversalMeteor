package me.blueslime.meteor.hytale.proxy;

import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.platforms.runtime.host.*;
import ru.hytalemodding.lineage.api.mod.ModContext;
import ru.hytalemodding.lineage.api.event.*;
import ru.hytalemodding.lineage.api.event.player.*;
import ru.hytalemodding.lineage.api.player.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** Experimental Lineage 0.4.0 event observations and exact native session fence. */
public final class LineagePresence implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:lineage-presence");

    public record Player(
        UUID id,
        UUID session,
        String username,
        PlayerState state,
        Optional<String> backend
    ) {}

    public record View(
        long revision,
        Map<UUID, Player> players
    ) {
        public View {
            players = Map.copyOf(players);
        }
    }

    public record Changed(
        long revision,
        Optional<Player> before,
        Optional<Player> after
    )
        implements Event {}

    private record Bound(
        ProxyPlayer player,
        Player snapshot
    ) {}

    private final ModContext mod;
    private final HostContext context;
    private final PlayerManager players;
    private final Map<UUID, Bound> bound = new HashMap<>();
    private volatile View view = new View(0, Map.of());
    private volatile boolean active;
    private boolean registered;
    private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
    private RegistrationHandle<LineagePresence> registration;

    LineagePresence(ModContext mod, HostContext context) {
        this.mod = mod;
        this.context = context;
        players = mod.getPlayers();
    }

    public static HostFeature feature(ModContext mod) {
        return HostFeature.of(ID, context -> new LineagePresence(mod, context));
    }

    public View snapshot() {
        return view;
    }

    @Override
    public void start() {
        registration = context.services().register(LineagePresence.class, this);
        active = true;
        mod.getEventBus().register(this);
        registered = true;
        for (var player : players.all()) {
            emit(remember(player, null, true));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void connected(PlayerConnectEvent event) {
        callback(() -> emit(remember(event.getPlayer(), null, false)));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void authenticated(PlayerAuthenticatedEvent event) {
        callback(() -> emit(remember(event.getPlayer(), event.getBackendId(), true)));
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void disconnected(PlayerDisconnectEvent event) {
        callback(() -> emit(remove(event.getPlayer())));
    }

    private void callback(Runnable work) {
        gate.readLock().lock();
        try {
            if (active) {
                work.run();
            }
        } catch (RuntimeException failure) {
            context.logger().error("Lineage player event failed", failure);
        } finally {
            gate.readLock().unlock();
        }
    }

    private synchronized Changed remember(
        ProxyPlayer nativePlayer,
        String backend,
        boolean requireCurrent
    ) {
        if (!active) {
            return null;
        }
        var id = nativePlayer.getId();
        var current = players.get(id);
        var previous = bound.get(id);
        if (current != null && current != nativePlayer
            || requireCurrent && current != nativePlayer) {
            return null;
        }
        if (previous == null && bound.size() >= 10000) {
            return null;
        }
        var token = previous != null && previous.player() == nativePlayer
            ? previous.snapshot().session()
            : UUID.randomUUID();
        var snapshot = new Player(
            id,
            token,
            nativePlayer.getUsername(),
            nativePlayer.getState(),
            Optional.ofNullable(
                backend == null ? nativePlayer.getBackendId() : backend
            )
        );
        if (previous != null
            && previous.snapshot().equals(snapshot)
            && previous.player() == nativePlayer) {
            return null;
        }
        bound.put(id, new Bound(nativePlayer, snapshot));
        return change(previous == null ? null : previous.snapshot(), snapshot);
    }

    private synchronized Changed remove(ProxyPlayer nativePlayer) {
        var old = bound.get(nativePlayer.getId());
        if (old == null || old.player() != nativePlayer) {
            return null;
        }
        bound.remove(nativePlayer.getId());
        return change(old.snapshot(), null);
    }

    private Changed change(Player before, Player after) {
        var map = new HashMap<>(view.players());
        if (after == null) {
            map.remove(before.id());
        } else {
            map.put(after.id(), after);
        }
        view = new View(Math.incrementExact(view.revision()), map);
        return new Changed(
            view.revision(),
            Optional.ofNullable(before),
            Optional.ofNullable(after)
        );
    }

    private void emit(Changed change) {
        if (change != null && !context.events().isClosed()) {
            context.events().publish(change);
        }
    }

    synchronized Optional<Player> session(ProxyPlayer player) {
        if (!active) {
            return Optional.empty();
        }
        var b = bound.get(player.getId());
        return b != null
            && b.player() == player
            && players.get(player.getId()) == player
            && player.getState() != PlayerState.DISCONNECTED
                ? Optional.of(b.snapshot())
                : Optional.empty();
    }

    synchronized Optional<ProxyPlayer> current(UUID id, UUID token) {
        if (!active) {
            return Optional.empty();
        }
        var b = bound.get(id);
        if (b == null || !b.snapshot().session().equals(token) || players.get(id) != b.player()) {
            return Optional.empty();
        }
        var state = b.player().getState();
        return state == PlayerState.AUTHENTICATED || state == PlayerState.PLAYING
            ? Optional.of(b.player())
            : Optional.empty();
    }

    @Override
    public void quiesce() {
        active = false;
        if (registered) {
            mod.getEventBus().unregister(this);
            registered = false;
        }
        try {
            if (!gate.writeLock()
                .tryLock(context.options().drainTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException("Lineage native callbacks still active");
            }
            try {
                synchronized (this) {
                    bound.clear();
                    view = new View(Math.incrementExact(view.revision()), Map.of());
                }
            } finally {
                gate.writeLock().unlock();
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted Lineage retirement", ex);
        }
    }

    @Override
    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
    }
}
