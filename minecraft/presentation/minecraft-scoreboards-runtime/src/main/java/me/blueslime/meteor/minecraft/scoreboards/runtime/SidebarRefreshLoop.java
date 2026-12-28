package me.blueslime.meteor.minecraft.scoreboards.runtime;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;
import me.blueslime.meteor.minecraft.scoreboards.catalog.SidebarCatalog;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/**
 * One bounded cadence, one outstanding refresh per viewer/session, no native reads on the
 * timer/compute lane.
 */
public final class SidebarRefreshLoop implements AutoCloseable {
    public record Captured(
        UUID session,
        ActionContext context
    ) {
        public Captured {
            Objects.requireNonNull(session);
            Objects.requireNonNull(context);
        }
    }

    public interface Port {
        /** Snapshot native attributes on their owning lane. Enforce expected player session. */
        CompletionStage<Captured> capture(PlayerSnapshot expected);

        /** Apply only to the same session, on a native owner lane or a fenced transport. */
        CompletionStage<Void> render(
            PlayerSnapshot expected,
            Captured context,
            Optional<SidebarFrame> frame
        );
    }

    private static final class State {
        final UUID session;
        boolean busy, initialized;
        Optional<SidebarFrame> applied = Optional.empty();

        State(UUID session) {
            this.session = session;
        }
    }

    private final PlayerDirectory players;
    private final SidebarCatalog catalog;
    private final Port port;
    private final Consumer<Throwable> errors;
    private final TimerScope timers;
    private final TaskScope renders;
    private final int capacity, batch, maxPending;
    private final Duration shutdownTimeout;
    private final Map<PlayerId, State> states = new HashMap<>();
    private final CompletableFuture<Void> drained = new CompletableFuture<>();
    private int pending, offset;
    private boolean closed, started;
    private long directoryRevision = -1;
    private List<PlayerSnapshot> viewers = List.of();

    public SidebarRefreshLoop(
        PlayerDirectory players,
        SidebarCatalog catalog,
        Port port,
        TaskExecutor computation,
        TimerScheduler scheduler,
        NamespacedKey owner,
        int capacity,
        int batch,
        int maxPending,
        Duration shutdownTimeout,
        Consumer<Throwable> errors
    ) {
        if (capacity < 1
            || capacity > 100_000
            || batch < 1
            || batch > capacity
            || maxPending < 1
            || maxPending > capacity
            || shutdownTimeout.isNegative()
            || shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("Sidebar refresh limits");
        }
        this.players = Objects.requireNonNull(players);
        this.catalog = Objects.requireNonNull(catalog);
        this.port = Objects.requireNonNull(port);
        this.errors = Objects.requireNonNull(errors);
        this.capacity = capacity;
        this.batch = batch;
        this.maxPending = maxPending;
        this.shutdownTimeout = shutdownTimeout;
        timers = scheduler.openScope(owner.child("cadence"));
        try {
            renders = computation.openScope(owner.child("render"));
        } catch (RuntimeException e) {
            timers.close();
            throw e;
        }
    }

    public synchronized void start(Duration interval) {
        if (closed || started) {
            throw new IllegalStateException("Sidebar cadence is closed/already started");
        }
        if (interval.compareTo(Duration.ofMillis(25)) < 0
            || interval.compareTo(Duration.ofMinutes(5)) > 0) {
            throw new IllegalArgumentException("Sidebar interval bounds");
        }
        timers.repeat(Duration.ZERO, interval, RepeatMode.FIXED_RATE_SKIP_MISSED, this::tick);
        started = true;
    }

    public void tick() {
        var view = players.snapshot();
        var work = new ArrayList<Map.Entry<PlayerSnapshot, State>>();
        synchronized (this) {
            if (closed) {
                return;
            }
            if (directoryRevision != view.revision()) {
                directoryRevision = view.revision();
                viewers = view.players().values().stream()
                    .sorted(Comparator.comparing(p -> p.id().value()))
                    .toList();
                offset = viewers.isEmpty() ? 0 : offset % viewers.size();
            }
            states.entrySet()
                .removeIf(
                    e -> {
                        var snapshot = view.players().get(e.getKey());
                        return snapshot == null
                            || !snapshot.session().equals(e.getValue().session);
                    }
                );
            if (viewers.isEmpty()) {
                return;
            }
            for (int scanned = 0; scanned < viewers.size() && work.size() < batch && pending < maxPending; scanned++) {
                var viewer = viewers.get(offset);
                offset = (offset + 1) % viewers.size();
                var state = states.get(viewer.id());
                if (state == null) {
                    if (states.size() >= capacity) {
                        continue;
                    }
                    state = new State(viewer.session());
                    states.put(viewer.id(), state);
                }
                if (state.busy) {
                    continue;
                }
                state.busy = true;
                pending++;
                work.add(Map.entry(viewer, state));
            }
        }
        for (var task : work) {
            capture(task.getKey(), task.getValue());
        }
    }

    private boolean current(PlayerSnapshot viewer, State state) {
        synchronized (this) {
            if (closed || states.get(viewer.id()) != state) {
                return false;
            }
        }
        return players.find(viewer.id())
            .filter(p -> p.session().equals(viewer.session()))
            .isPresent();
    }

    private void capture(PlayerSnapshot viewer, State state) {
        if (!current(viewer, state)) {
            finished(viewer, state, null);
            return;
        }
        try {
            port.capture(viewer)
                .whenComplete(
                    (captured, error) -> {
                        if (error != null) {
                            finished(viewer, state, error);
                            return;
                        }
                        if (!current(viewer, state)) {
                            finished(viewer, state, null);
                            return;
                        }
                        if (captured == null
                            || !captured.session().equals(viewer.session())
                            || !captured.context()
                                .player()
                                .filter(viewer.id().value()::equals)
                                .isPresent()) {
                            finished(
                                viewer,
                                state,
                                new CancellationException(
                                    "Invalid captured sidebar context"
                                )
                            );
                            return;
                        }
                        prepare(viewer, state, captured);
                    }
                );
        } catch (RuntimeException e) {
            finished(viewer, state, e);
        }
    }

    private void prepare(PlayerSnapshot viewer, State state, Captured captured) {
        try {
            renders.submit(
                token -> {
                    token.checkpoint();
                    return catalog.select(captured.context());
                }
            )
                .result()
                .whenComplete(
                    (result, error) -> {
                        if (error != null) {
                            finished(viewer, state, error);
                            return;
                        }
                        Optional<SidebarFrame> frame;
                        try {
                            frame = result.orThrow();
                        } catch (RuntimeException e) {
                            finished(viewer, state, e);
                            return;
                        }
                        if (!current(viewer, state)) {
                            finished(viewer, state, null);
                            return;
                        }
                        synchronized (this) {
                            if (state.initialized && state.applied.equals(frame)) {
                                finished(viewer, state, null);
                                return;
                            }
                        }
                        try {
                            port.render(viewer, captured, frame)
                                .whenComplete(
                                    (v, e) -> {
                                        synchronized (this) {
                                            if (e == null
                                                && states.get(viewer.id()) == state) {
                                                state.applied = frame;
                                                state.initialized = true;
                                            }
                                        }
                                        finished(viewer, state, e);
                                    }
                                );
                        } catch (RuntimeException e) {
                            finished(viewer, state, e);
                        }
                    }
                );
        } catch (RuntimeException e) {
            finished(viewer, state, e);
        }
    }

    private void finished(PlayerSnapshot viewer, State state, Throwable error) {
        boolean complete;
        synchronized (this) {
            if (!state.busy) {
                return;
            }
            state.busy = false;
            pending--;
            complete = closed && pending == 0;
        }
        if (complete) {
            drained.complete(null);
        }
        if (error != null && !(error instanceof CancellationException)) {
            try {
                errors.accept(error);
            } catch (RuntimeException ignored) {}
        }
    }

    public synchronized int pending() {
        return pending;
    }

    public CompletionStage<Void> stop() {
        boolean complete;
        synchronized (this) {
            closed = true;
            complete = pending == 0;
        }
        timers.shutdown();
        renders.shutdown();
        if (complete) {
            drained.complete(null);
        }
        return drained.minimalCompletionStage();
    }

    @Override
    public void close() {
        stop();
        timers.close();
        renders.close();
        try {
            drained.get(shutdownTimeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Sidebar refresh retirement interrupted", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException(
                "Sidebar port callbacks remain physically outstanding",
                e
            );
        }
        synchronized (this) {
            states.clear();
            viewers = List.of();
        }
    }
}
