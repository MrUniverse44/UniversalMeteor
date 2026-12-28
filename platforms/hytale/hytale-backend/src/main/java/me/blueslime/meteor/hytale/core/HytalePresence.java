package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.event.EventPriority;
import com.hypixel.hytale.registry.Registration;
import com.hypixel.hytale.server.core.event.events.player.*;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import com.hypixel.hytale.server.core.universe.*;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.events.Event;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/** Local Hytale presence, not a Minecraft player model. Native identity never escapes. */
public final class HytalePresence implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:hytale-presence");

    public enum State {
        CONNECTING,
        READY
    }

    public record Player(
        UUID id,
        UUID session,
        String username,
        Optional<UUID> world,
        Locale locale,
        State state,
        Instant observedAt
    ) {
        public Player {
            Objects.requireNonNull(id);
            Objects.requireNonNull(session);
            Objects.requireNonNull(username);
            Objects.requireNonNull(world);
            Objects.requireNonNull(locale);
            Objects.requireNonNull(state);
            Objects.requireNonNull(observedAt);
        }
    }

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

    public record ConnectionAttempt(
        UUID id,
        String username,
        boolean referral
    ) implements Event {}

    private record Bound(
        PlayerRef nativeRef,
        Player snapshot
    ) {}

    private final PluginBase plugin;
    private final HostContext context;
    private final Supplier<Universe> universe;
    private final int capacity;
    private final Map<UUID, Bound> bindings = new HashMap<>();
    private final List<Registration> listeners = new ArrayList<>();
    private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
    private volatile View view = new View(0, Map.of());
    private volatile boolean active;
    private RegistrationHandle<HytalePresence> registration;

    HytalePresence(
        PluginBase plugin,
        HostContext context,
        Supplier<Universe> universe,
        int capacity
    ) {
        this.plugin = Objects.requireNonNull(plugin);
        this.context = Objects.requireNonNull(context);
        this.universe = Objects.requireNonNull(universe);
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity");
        }
        this.capacity = capacity;
    }

    public static HostFeature feature(PluginBase plugin, int capacity) {
        return HostFeature.of(
            ID,
            context -> new HytalePresence(plugin, context, Universe::get, capacity)
        );
    }

    public View snapshot() {
        return view;
    }

    public Optional<Player> find(UUID id) {
        return Optional.ofNullable(view.players().get(Objects.requireNonNull(id)));
    }

    public List<Player> findByName(String username) {
        return view.players().values().stream()
            .filter(p -> p.username().equalsIgnoreCase(username))
            .sorted(Comparator.comparing(Player::id))
            .toList();
    }

    @Override
    public void start() {
        registration = context.services().register(HytalePresence.class, this);
        active = true;
        var events = plugin.getEventRegistry();
        listeners.add(
            events.register(
                PlayerSetupConnectEvent.class,
                event -> callback(
                    () -> {
                        context.events()
                            .publish(
                                new ConnectionAttempt(
                                    event.getUuid(),
                                    event.getUsername(),
                                    event.isReferralConnection()
                                )
                            );
                    }
                )
            )
        );
        listeners.add(
            events.registerAsync(
                EventPriority.LAST,
                PlayerConnectEvent.class,
                stage -> stage.thenApply(
                    event -> {
                        callback(
                            () -> emit(
                                upsert(
                                    event.getPlayerRef(),
                                    State.CONNECTING,
                                    Optional.empty(),
                                    true
                                )
                            )
                        );
                        return event;
                    }
                )
            )
        );
        listeners.add(
            events.registerGlobal(
                EventPriority.LAST,
                PlayerReadyEvent.class,
                event -> callback(
                    () -> {
                        var ref = event.getPlayer().getPlayerRef();
                        if (ref != null) {
                            emit(
                                upsert(
                                    ref,
                                    State.READY,
                                    Optional.ofNullable(
                                        ref.getWorldUuid()
                                    ),
                                    true
                                )
                            );
                        }
                    }
                )
            )
        );
        listeners.add(
            events.registerGlobal(
                EventPriority.LAST,
                RemovedPlayerFromWorldEvent.class,
                event -> callback(
                    () -> {
                        var ref = event.getHolder()
                            .getComponent(
                                PlayerRef.getComponentType()
                            );
                        if (ref != null) {
                            emit(
                                markWorldRemoved(
                                    ref,
                                    event.getWorld()
                                        .getWorldConfig()
                                        .getUuid()
                                )
                            );
                        }
                    }
                )
            )
        );
        listeners.add(
            events.register(
                EventPriority.LAST,
                PlayerDisconnectEvent.class,
                event -> callback(() -> emit(remove(event.getPlayerRef())))
            )
        );
        var u = universe.get();
        if (u != null) {
            for (var ref : u.getPlayers()) {
                callback(
                    () -> emit(
                        upsert(
                            ref,
                            ref.getReference() == null
                                ? State.CONNECTING
                                : State.READY,
                            Optional.ofNullable(ref.getWorldUuid()),
                            true
                        )
                    )
                );
            }
        }
    }

    private void callback(Runnable action) {
        gate.readLock().lock();
        try {
            if (active) {
                action.run();
            }
        } catch (RuntimeException failure) {
            context.logger().error("Hytale presence callback failed", failure);
        } finally {
            gate.readLock().unlock();
        }
    }

    private synchronized Changed upsert(
        PlayerRef ref,
        State state,
        Optional<UUID> world,
        boolean create
    ) {
        if (!active) {
            return null;
        }
        UUID id = ref.getUuid();
        var previous = bindings.get(id);
        var u = universe.get();
        var current = u == null ? null : u.getPlayer(id);
        // The connect event may precede Universe insertion. A different live handle always wins.
        if (current != null && current != ref) {
            return null;
        }
        if (state == State.READY && current != ref) {
            return null;
        }
        if (previous == null && !create) {
            return null;
        }
        if (previous == null && bindings.size() >= capacity) {
            context.logger().warn("Hytale presence capacity exceeded");
            return null;
        }
        if (previous != null
            && previous.nativeRef() == ref
            && previous.snapshot().state() == State.READY
            && state == State.CONNECTING) {
            return null;
        }
        var session = previous != null && previous.nativeRef() == ref
            ? previous.snapshot().session()
            : UUID.randomUUID();
        var language = ref.getLanguage();
        var locale = language == null ? Locale.ROOT : Locale.forLanguageTag(language.replace('_', '-'));
        var next = new Player(id, session, ref.getUsername(), world, locale, state, Instant.now());
        bindings.put(id, new Bound(ref, next));
        return change(previous == null ? null : previous.snapshot(), next);
    }

    private synchronized Changed markWorldRemoved(PlayerRef ref, UUID world) {
        var old = bindings.get(ref.getUuid());
        if (old == null
            || old.nativeRef() != ref
            || !old.snapshot().world().filter(world::equals).isPresent()) {
            return null;
        }
        var p = old.snapshot();
        var next = new Player(
            p.id(),
            p.session(),
            p.username(),
            Optional.empty(),
            p.locale(),
            State.CONNECTING,
            Instant.now()
        );
        bindings.put(p.id(), new Bound(ref, next));
        return change(p, next);
    }

    private synchronized Changed remove(PlayerRef ref) {
        var old = bindings.get(ref.getUuid());
        if (old == null || old.nativeRef() != ref) {
            return null;
        }
        bindings.remove(ref.getUuid());
        return change(old.snapshot(), null);
    }

    private Changed change(Player before, Player after) {
        var map = new HashMap<>(view.players());
        if (after != null) {
            map.put(after.id(), after);
        } else {
            map.remove(before.id());
        }
        view = new View(Math.incrementExact(view.revision()), map);
        // Event carries revision to prevent stale observations. Callback never exposes native
        // handles.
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

    synchronized Optional<Player> session(PlayerRef nativeRef) {
        if (!active) {
            return Optional.empty();
        }
        var b = bindings.get(nativeRef.getUuid());
        var u = universe.get();
        return b != null
            && b.nativeRef() == nativeRef
            && u != null
            && u.getPlayer(nativeRef.getUuid()) == nativeRef
                ? Optional.of(b.snapshot())
                : Optional.empty();
    }

    synchronized Optional<PlayerRef> current(UUID id, UUID session) {
        var b = bindings.get(id);
        return b != null && current(b.nativeRef(), session)
            ? Optional.of(b.nativeRef())
            : Optional.empty();
    }

    synchronized boolean current(PlayerRef ref, UUID session) {
        return session(ref).filter(p -> p.session().equals(session)).isPresent();
    }

    @Override
    public void quiesce() {
        active = false;
        listeners.removeIf(
            listener -> {
                if (listener.isRegistered()) {
                    listener.unregister();
                }
                return true;
            }
        );
        try {
            if (!gate.writeLock()
                .tryLock(context.options().drainTimeout().toNanos(), TimeUnit.NANOSECONDS)) {
                throw new IllegalStateException("Hytale player callbacks still active");
            }
            try {
                synchronized (this) {
                    bindings.clear();
                    view = new View(Math.incrementExact(view.revision()), Map.of());
                }
            } finally {
                gate.writeLock().unlock();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Hytale player retirement interrupted", interrupted);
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
