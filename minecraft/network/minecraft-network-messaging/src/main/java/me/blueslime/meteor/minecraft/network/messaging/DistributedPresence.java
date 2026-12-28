package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/**
 * Periodic full-state heartbeat and lease sweep. Broker and timers are borrowed. Close only this
 * subscription/scope.
 */
public final class DistributedPresence implements AutoCloseable {
    private final MessagingService bus;
    private final PresenceDirectory directory;
    private final TimerScope timers;
    private final List<MessageSubscription> subscriptions;
    private final int wireLimit;
    private final Optional<PresenceEpochAuthority> authority;
    private final long fence;
    private final PlayerDirectory players;
    private final Optional<BackendDirectory> backends;
    private final PresenceHeartbeat.Role role;
    private final Optional<ServerId> localBackend;
    private final Duration lease, interval;
    private final long started;
    private final UUID generation = UUID.randomUUID();
    private long playerRevision = -1, backendRevision = -1;
    private List<PresenceHeartbeat.PlayerPresence> playerRows = List.of();
    private List<PresenceHeartbeat.BackendPresence> backendRows = List.of();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicBoolean publishing = new AtomicBoolean();
    private final LongAdder failures = new LongAdder();
    private volatile boolean closed;

    public DistributedPresence(
        MessagingService bus,
        TimerScheduler scheduler,
        PresenceDirectory directory,
        PlayerDirectory players,
        Optional<BackendDirectory> backends,
        PresenceHeartbeat.Role role,
        Optional<ServerId> localBackend,
        Duration interval,
        Duration lease
    ) {
        this(
            bus,
            scheduler,
            directory,
            players,
            backends,
            role,
            localBackend,
            interval,
            lease,
            Optional.empty()
        );
    }

    public DistributedPresence(
        MessagingService bus,
        TimerScheduler scheduler,
        PresenceDirectory directory,
        PlayerDirectory players,
        Optional<BackendDirectory> backends,
        PresenceHeartbeat.Role role,
        Optional<ServerId> localBackend,
        Duration interval,
        Duration lease,
        PresenceEpochAuthority authority
    ) {
        this(
            bus,
            scheduler,
            directory,
            players,
            backends,
            role,
            localBackend,
            interval,
            lease,
            Optional.of(authority)
        );
    }

    private DistributedPresence(
        MessagingService bus,
        TimerScheduler scheduler,
        PresenceDirectory directory,
        PlayerDirectory players,
        Optional<BackendDirectory> backends,
        PresenceHeartbeat.Role role,
        Optional<ServerId> localBackend,
        Duration interval,
        Duration lease,
        Optional<PresenceEpochAuthority> authority
    ) {
        this.bus = Objects.requireNonNull(bus);
        this.directory = Objects.requireNonNull(directory);
        this.players = Objects.requireNonNull(players);
        this.backends = Objects.requireNonNull(backends);
        this.role = Objects.requireNonNull(role);
        this.localBackend = Objects.requireNonNull(localBackend);
        this.interval = Objects.requireNonNull(interval);
        this.lease = Objects.requireNonNull(lease);
        if (interval.toMillis() < 100
            || lease.compareTo(interval.multipliedBy(2)) < 0
            || lease.compareTo(Duration.ofMinutes(2)) > 0
            || !lease.equals(Duration.ofMillis(lease.toMillis()))) {
            throw new IllegalArgumentException("Heartbeat lease must cover at least two ticks");
        }
        wireLimit = bus.wireLimit().orElse(1_048_576);
        if (wireLimit < 4096) {
            throw new IllegalArgumentException(
                "Presence requires a messaging wire limit of at least 4096 bytes"
            );
        }
        this.authority = Objects.requireNonNull(authority);
        fence = authority.map(a -> a.acquire(bus.node())).orElse(0L);
        if (authority.isPresent() && fence < 1) {
            throw new IllegalStateException("Presence authority returned invalid fencing epoch");
        }
        started = System.currentTimeMillis();
        timers = scheduler.openScope(bus.node().child("presence"));
        var subs = new ArrayList<MessageSubscription>(2);
        try {
            var heartbeatTopic = authority.isPresent()
                ? PresenceHeartbeat.FENCED_TOPIC
                : PresenceHeartbeat.TOPIC;
            var frameTopic = authority.isPresent() ? PresenceFrame.FENCED_TOPIC : PresenceFrame.TOPIC;
            subs.add(
                bus.subscribe(
                    heartbeatTopic,
                    (e, h) -> {
                        if (valid(e, h)) {
                            directory.receive(e.sender(), h, wireAge(e));
                        }
                    }
                )
            );
            subs.add(
                bus.subscribe(
                    frameTopic,
                    (e, frame) -> {
                        if (valid(e, frame.fragment())) {
                            directory.receive(e.sender(), frame, wireAge(e));
                        }
                    }
                )
            );
            subscriptions = List.copyOf(subs);
            timers.repeat(Duration.ZERO, interval, RepeatMode.FIXED_DELAY, this::heartbeat);
            timers.repeat(Duration.ZERO, interval, RepeatMode.FIXED_DELAY, directory::sweep);
        } catch (RuntimeException e) {
            subs.forEach(MessageSubscription::close);
            timers.close();
            throw e;
        }
    }

    public PresenceDirectory.View view() {
        return directory.snapshot();
    }

    public long fencingEpoch() {
        return fence;
    }

    private boolean valid(MessageEnvelope envelope, PresenceHeartbeat beat) {
        return beat.node().equals(envelope.sender())
            && beat.startedMillis() <= envelope.createdAt().toEpochMilli()
            && authority
                .map(a -> a.current(beat.node(), beat.fencingEpoch()))
                .orElse(beat.fencingEpoch() == 0);
    }

    private boolean ownsEpoch() {
        return authority.map(a -> a.current(bus.node(), fence)).orElse(true);
    }

    public long failedPublications() {
        return failures.sum();
    }

    private static Duration wireAge(MessageEnvelope e) {
        var age = Duration.between(e.createdAt(), Instant.now());
        return age.isNegative() ? Duration.ZERO : age;
    }

    private PresenceHeartbeat message(boolean online) {
        if (!online) {
            return new PresenceHeartbeat(
                bus.node(),
                generation,
                started,
                sequence.incrementAndGet(),
                role,
                false,
                lease,
                List.of(),
                List.of(),
                fence
            );
        }
        var p = players.snapshot();
        if (p.revision() != playerRevision) {
            playerRows = p.players().values().stream()
                .sorted(Comparator.comparing(x -> x.id().value()))
                .map(
                    x -> new PresenceHeartbeat.PlayerPresence(
                        x.id(),
                        x.name(),
                        x.server().or(() -> localBackend)
                    )
                )
                .toList();
            playerRevision = p.revision();
        }
        if (backends.isPresent()) {
            var b = backends.orElseThrow().snapshot();
            if (b.revision() != backendRevision) {
                backendRows = b.backends().values().stream()
                    .map(
                        x -> new PresenceHeartbeat.BackendPresence(
                            x.backend().id(),
                            x.observation().health()
                        )
                    )
                    .sorted(Comparator.comparing(x -> x.id().value()))
                    .toList();
                backendRevision = b.revision();
            }
        }
        return new PresenceHeartbeat(
            bus.node(),
            generation,
            started,
            sequence.incrementAndGet(),
            role,
            true,
            lease,
            playerRows,
            backendRows,
            fence
        );
    }

    private CompletionStage<MessageTransport.Receipt> publishHeartbeat(PresenceHeartbeat msg) {
        var frames = PresenceFrame.split(msg, wireLimit);
        var heartbeatTopic = authority.isPresent() ? PresenceHeartbeat.FENCED_TOPIC : PresenceHeartbeat.TOPIC;
        var frameTopic = authority.isPresent() ? PresenceFrame.FENCED_TOPIC : PresenceFrame.TOPIC;
        if (frames.isEmpty()) {
            return bus.send(heartbeatTopic, Optional.empty(), msg, lease);
        }
        // Every part has the same publication time and lease. Bounded sequential publication
        // avoids exhausting a small outbound executor when a large network is captured.
        Instant created = Instant.now();
        CompletionStage<MessageTransport.Receipt> stage = CompletableFuture.completedStage(null);
        for (var frame : frames) {
            stage = stage.thenCompose(
                previous -> bus.publish(
                    MessageEnvelope.event(
                        bus.node(),
                        Optional.empty(),
                        frameTopic.key(),
                        frameTopic.version(),
                        created,
                        lease,
                        frameTopic.codec().encode(frame)
                    )
                )
            );
        }
        return stage;
    }

    private void heartbeat() {
        if (closed || !publishing.compareAndSet(false, true)) {
            return;
        }
        try {
            if (!ownsEpoch()) {
                failures.increment();
                publishing.set(false);
                return;
            }
            final PresenceHeartbeat msg;
            synchronized (this) {
                if (closed) {
                    publishing.set(false);
                    return;
                }
                msg = message(true);
            }
            directory.receive(bus.node(), msg);
            publishHeartbeat(msg)
                .whenComplete(
                    (r, e) -> {
                        if (e != null) {
                            failures.increment();
                        }
                        publishing.set(false);
                    }
                );
        } catch (RuntimeException e) {
            failures.increment();
            publishing.set(false);
        }
    }

    /** Optionally publish graceful departure. Shutdown correctness still relies on lease expiry. */
    public CompletionStage<MessageTransport.Receipt> withdraw() {
        final PresenceHeartbeat msg;
        synchronized (this) {
            if (closed) {
                return CompletableFuture.failedStage(
                    new IllegalStateException("Presence already closed")
                );
            }
            closed = true;
            msg = message(false);
        }
        timers.shutdown();
        try {
            if (!ownsEpoch()) {
                return CompletableFuture.failedStage(
                    new IllegalStateException("Presence epoch was superseded")
                );
            }
            directory.receive(bus.node(), msg);
            return publishHeartbeat(msg);
        } catch (RuntimeException failure) {
            return CompletableFuture.failedStage(failure);
        }
    }

    @Override
    public void close() {
        closed = true;
        subscriptions.forEach(MessageSubscription::close);
        timers.close();
        try {
            for (var sub : subscriptions) {
                if (!sub.awaitIdle(Duration.ofSeconds(10))) {
                    throw new IllegalStateException("Presence callbacks outstanding");
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted draining presence", e);
        }
    }
}
