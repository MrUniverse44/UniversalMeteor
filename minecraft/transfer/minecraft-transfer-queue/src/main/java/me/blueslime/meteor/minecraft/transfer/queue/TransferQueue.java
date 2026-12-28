package me.blueslime.meteor.minecraft.transfer.queue;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.players.api.PlayerSnapshot;
import me.blueslime.meteor.minecraft.transfer.api.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Consumer;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Optional neutral queue. Per-target FIFO, bounded global membership, rate windows, delayed starts,
 * explicit retryable outcomes and session fencing. Native transfers remain fenced until physical
 * completion, even when shutdown/expiry makes a retry inappropriate.
 *
 * <p>The adapter must honor TransferRequest.expectedSession at the native execution point.
 * REQUESTED is not CONNECTED and is never automatically retried.
 */
public final class TransferQueue implements TransferService, AutoCloseable {
    public record Limits(
        int maxPlayers,
        int maxPerTarget,
        int maxTargets,
        int maxInFlight,
        int maxDispatchPerTick,
        Duration tickInterval,
        Duration shutdownTimeout
    ) {
        public Limits {
            Objects.requireNonNull(tickInterval);
            Objects.requireNonNull(shutdownTimeout);
            if (maxPlayers < 1
                || maxPerTarget < 1
                || maxPerTarget > maxPlayers
                || maxTargets < 1
                || maxTargets > maxPlayers
                || maxInFlight < 1
                || maxInFlight > maxPlayers
                || maxDispatchPerTick < 1
                || maxDispatchPerTick > maxInFlight
                || tickInterval.toMillis() < 1
                || tickInterval.compareTo(Duration.ofSeconds(5)) > 0
                || shutdownTimeout.toMillis() < 1
                || shutdownTimeout.compareTo(Duration.ofMinutes(2)) > 0) {
                throw new IllegalArgumentException("Invalid transfer queue limits");
            }
        }

        public static Limits defaults() {
            return new Limits(
                10_000,
                2000,
                128,
                64,
                32,
                Duration.ofMillis(50),
                Duration.ofSeconds(10)
            );
        }
    }

    public record Policy(
        int maxPerWindow,
        Duration window,
        Duration retryDelay,
        Duration queueLifetime,
        int maxAttempts,
        Set<Status> retryable,
        Duration pendingInterval
    ) {
        public Policy(
            int maxPerWindow,
            Duration window,
            Duration retryDelay,
            Duration queueLifetime,
            int maxAttempts,
            Set<Status> retryable
        ) {
            this(
                maxPerWindow,
                window,
                retryDelay,
                queueLifetime,
                maxAttempts,
                retryable,
                Duration.ofSeconds(1)
            );
        }

        public Policy {
            Objects.requireNonNull(pendingInterval);
            Objects.requireNonNull(window);
            Objects.requireNonNull(retryDelay);
            Objects.requireNonNull(queueLifetime);
            retryable = Set.copyOf(retryable);
            if (maxPerWindow < 1
                || window.toMillis() < 1
                || window.compareTo(Duration.ofHours(1)) > 0
                || retryDelay.toMillis() < 1
                || retryDelay.compareTo(Duration.ofMinutes(5)) > 0
                || queueLifetime.toMillis() < 1
                || queueLifetime.compareTo(Duration.ofHours(1)) > 0
                || pendingInterval.toMillis() < 1
                || pendingInterval.compareTo(Duration.ofMinutes(5)) > 0
                || maxAttempts < 1
                || maxAttempts > 100
                || !Set.of(Status.BUSY, Status.FAILED).containsAll(retryable)) {
                throw new IllegalArgumentException("Invalid transfer policy");
            }
        }

        /**
         * FAILED can be an uncertain native result. Opt in to its retry only for an adapter with
         * definitive failure.
         */
        public static Policy defaults() {
            return new Policy(
                Integer.MAX_VALUE,
                Duration.ofSeconds(1),
                Duration.ofMillis(250),
                Duration.ofMinutes(2),
                4,
                Set.of(Status.BUSY)
            );
        }
    }

    public enum State {
        WAITING,
        IN_FLIGHT,
        TERMINAL
    }

    public enum Admission {
        JOINED,
        REPLACED,
        CANCELLED,
        REJECTED
    }

    public record QueueView(
        State state,
        int position,
        int amount,
        int attempts
    ) {}

    public enum EventType {
        JOINED,
        PENDING,
        ATTEMPT,
        RETRY_SCHEDULED,
        TERMINAL
    }

    public enum ExitReason {
        CANCELLED,
        REPLACED,
        PLAYER_QUIT,
        SESSION_CHANGED,
        EXPIRED,
        SHUTDOWN,
        CONNECTED,
        REQUEST_SENT,
        REJECTED,
        FAILED,
        UNCERTAIN
    }

    public record QueueEvent(
        EventType type,
        TransferRequest request,
        QueueView view,
        Optional<ExitReason> exit,
        Optional<Result> result
    ) {
        public QueueEvent {
            Objects.requireNonNull(type);
            Objects.requireNonNull(request);
            Objects.requireNonNull(view);
            Objects.requireNonNull(exit);
            Objects.requireNonNull(result);
        }
    }

    public record Submission(
        Admission admission,
        Ticket ticket
    ) {
        public Submission {
            Objects.requireNonNull(admission);
            Objects.requireNonNull(ticket);
        }
    }

    public interface Ticket {
        UUID id();

        TransferRequest request();

        QueueView snapshot();

        CompletionStage<Result> result();

        default CompletionStage<TransferReceipt> receipt() {
            return result().thenApply(value -> TransferReceipt.of(request(), value));
        }

        /** Cancellation is only accepted before a native transfer starts. */
        boolean cancel();
    }

    private static final class Route {
        final TransferRequest.Target target;
        final Policy policy;
        final LinkedHashMap<PlayerId, Entry> waiting = new LinkedHashMap<>();
        long windowStart;
        int used, inFlight;

        Route(TransferRequest.Target target, Policy policy, long now) {
            this.target = target;
            this.policy = policy;
            windowStart = now;
        }

        int size() {
            return waiting.size() + inFlight;
        }

        void refresh(long now) {
            if (now - windowStart >= policy.window().toNanos()) {
                windowStart = now;
                used = 0;
            }
        }
    }

    private static final class Entry {
        final TransferRequest request;
        final Route route;
        final long deadline;
        final long sequence;
        final CompletableFuture<Result> result = new CompletableFuture<>();
        long due, pendingAt;
        int attempts;
        State state = State.WAITING;
        final Queue<QueueEvent> events = new ConcurrentLinkedQueue<>();
        final AtomicBoolean draining = new AtomicBoolean(), pendingQueued = new AtomicBoolean();

        Entry(TransferRequest request, Route route, long due, long deadline, long sequence) {
            this.request = request;
            this.route = route;
            this.due = due;
            this.deadline = deadline;
            this.sequence = sequence;
        }
    }

    private record Resolution(
        Entry entry,
        Result result
    ) {}

    private final TransferService delegate;
    private final PlayerDirectory players;
    private final Limits limits;
    private final Function<TransferRequest.Target, Policy> policies;
    private final LongSupplier nano;
    private final Consumer<QueueEvent> observer;
    private final Consumer<Throwable> observerErrors;
    private final TimerScope timers;
    private final TimerHandle ticker;
    private final Map<TransferRequest.Target, Route> routes = new HashMap<>();
    private final ArrayDeque<Route> rotation = new ArrayDeque<>();
    private final Map<PlayerId, Entry> members = new HashMap<>();
    private final NavigableSet<Entry> expiry = new TreeSet<>(
        (a, b) -> {
            // Deadlines are at most one hour ahead of their enqueue timestamp. Relative
            // comparison tolerates nanoTime wrap.
            int time = Long.compare(a.deadline - b.deadline, 0);
            return time != 0 ? time : Long.compare(a.sequence, b.sequence);
        }
    );
    private final NavigableSet<Entry> notifications = new TreeSet<>(
        (a, b) -> {
            int time = Long.compare(a.pendingAt - b.pendingAt, 0);
            return time != 0 ? time : Long.compare(a.sequence, b.sequence);
        }
    );
    private long sequence;
    private int inFlight;
    private boolean closed;

    public TransferQueue(
        TransferService delegate,
        PlayerDirectory players,
        TimerScheduler scheduler,
        NamespacedKey owner,
        Limits limits,
        Function<TransferRequest.Target, Policy> policies
    ) {
        this(
            delegate,
            players,
            scheduler,
            owner,
            limits,
            policies,
            System::nanoTime,
            null,
            e -> {}
        );
    }

    /**
     * Observer callbacks run outside queue locks. Observers should enqueue native/slow work and
     * return promptly.
     */
    public TransferQueue(
        TransferService delegate,
        PlayerDirectory players,
        TimerScheduler scheduler,
        NamespacedKey owner,
        Limits limits,
        Function<TransferRequest.Target, Policy> policies,
        Consumer<QueueEvent> observer,
        Consumer<Throwable> observerErrors
    ) {
        this(
            delegate,
            players,
            scheduler,
            owner,
            limits,
            policies,
            System::nanoTime,
            Objects.requireNonNull(observer),
            observerErrors
        );
    }

    TransferQueue(
        TransferService delegate,
        PlayerDirectory players,
        TimerScheduler scheduler,
        NamespacedKey owner,
        Limits limits,
        Function<TransferRequest.Target, Policy> policies,
        LongSupplier nano
    ) {
        this(delegate, players, scheduler, owner, limits, policies, nano, null, e -> {});
    }

    private TransferQueue(
        TransferService delegate,
        PlayerDirectory players,
        TimerScheduler scheduler,
        NamespacedKey owner,
        Limits limits,
        Function<TransferRequest.Target, Policy> policies,
        LongSupplier nano,
        Consumer<QueueEvent> observer,
        Consumer<Throwable> observerErrors
    ) {
        this.observer = observer;
        this.observerErrors = Objects.requireNonNull(observerErrors);
        this.delegate = Objects.requireNonNull(delegate);
        this.players = Objects.requireNonNull(players);
        this.limits = Objects.requireNonNull(limits);
        this.policies = Objects.requireNonNull(policies);
        this.nano = Objects.requireNonNull(nano);
        timers = Objects.requireNonNull(scheduler).openScope(Objects.requireNonNull(owner));
        try {
            ticker = timers.repeat(
                Duration.ZERO,
                limits.tickInterval(),
                RepeatMode.FIXED_DELAY,
                this::tick
            );
        } catch (RuntimeException | Error failure) {
            timers.close();
            throw failure;
        }
    }

    @Override
    public CompletionStage<Result> transfer(TransferRequest request) {
        return enqueue(request, Duration.ZERO).ticket().result();
    }

    public Submission enqueue(TransferRequest request, Duration delay) {
        return admit(request, delay, false);
    }

    /**
     * Same queued target toggles off. Another target can atomically replace a waiting request,
     * never an in-flight transfer.
     */
    public Submission enqueueOrToggle(TransferRequest request, Duration delay) {
        return admit(request, delay, true);
    }

    private Submission admit(TransferRequest request, Duration delay, boolean toggle) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(delay);
        if (delay.isNegative() || delay.compareTo(Duration.ofHours(1)) > 0) {
            throw new IllegalArgumentException("Invalid transfer delay");
        }
        var session = players.find(request.player()).map(PlayerSnapshot::session);
        if (session.isEmpty()) {
            return rejected(request, Status.PLAYER_OFFLINE);
        }
        if (!request.matchesSession(session)) {
            return rejected(request, Status.SESSION_CHANGED);
        }
        var fenced = request.forSession(session.orElseThrow());
        // Policy callback may execute plugin code. Never call it with the queue lock held.
        Policy policy = Objects.requireNonNull(policies.apply(request.target()));
        if (delay.compareTo(policy.queueLifetime()) >= 0) {
            return rejected(request, Status.EXPIRED);
        }
        Entry replaced = null, added = null;
        Submission result;
        synchronized (this) {
            if (closed) {
                return rejected(fenced, Status.CANCELLED);
            }
            var existing = members.get(fenced.player());
            if (existing != null) {
                if (!toggle || existing.state == State.IN_FLIGHT) {
                    return rejected(fenced, Status.BUSY);
                }
                if (existing.request.target().equals(fenced.target())
                    && existing.request.expectedSession().equals(fenced.expectedSession())) {
                    remove(existing);
                    replaced = existing;
                    emit(
                        existing,
                        EventType.TERMINAL,
                        ExitReason.CANCELLED,
                        Result.of(Status.CANCELLED)
                    );
                    result = new Submission(Admission.CANCELLED, new EntryTicket(existing));
                } else {
                    result = null; // Replaced only after the new destination passes all capacity
                                   // checks below.
                }
            } else {
                result = null;
            }
            if (result == null) {
                if (existing == null && members.size() >= limits.maxPlayers()) {
                    return rejected(fenced, Status.BUSY);
                }
                var route = routes.get(fenced.target());
                long now = nano.getAsLong();
                if (route != null && !route.policy.equals(policy)) {
                    return rejected(fenced, Status.DENIED);
                }
                if (route == null && routes.size() >= limits.maxTargets()) {
                    return rejected(fenced, Status.BUSY);
                }
                if (route != null
                    && route.size() >= limits.maxPerTarget()
                    && (existing == null || existing.route != route)) {
                    return rejected(fenced, Status.BUSY);
                }
                if (existing != null) {
                    remove(existing);
                    replaced = existing;
                    emit(
                        existing,
                        EventType.TERMINAL,
                        ExitReason.REPLACED,
                        Result.of(Status.CANCELLED)
                    );
                }
                if (route == null) {
                    route = new Route(fenced.target(), policy, now);
                    routes.put(route.target, route);
                    rotation.addLast(route);
                }
                var entry = new Entry(
                    fenced,
                    route,
                    now + delay.toNanos(),
                    now + policy.queueLifetime().toNanos(),
                    ++sequence
                );
                route.waiting.put(fenced.player(), entry);
                members.put(fenced.player(), entry);
                expiry.add(entry);
                schedulePending(entry, now);
                emit(entry, EventType.JOINED, null, null);
                added = entry;
                result = new Submission(
                    replaced == null ? Admission.JOINED : Admission.REPLACED,
                    new EntryTicket(entry)
                );
            }
        }
        if (replaced != null) {
            replaced.result.complete(
                new Result(
                    Status.CANCELLED,
                    result.admission() == Admission.REPLACED
                        ? "Replaced by another destination"
                        : "Toggled off"
                )
            );
            drain(replaced);
        }
        if (added != null) {
            drain(added);
        }
        return result;
    }

    private Submission rejected(TransferRequest request, Status status) {
        return new Submission(
            Admission.REJECTED,
            new Ticket() {
                public UUID id() {
                    return request.requestId();
                }

                public TransferRequest request() {
                    return request;
                }

                public QueueView snapshot() {
                    return new QueueView(State.TERMINAL, 0, 0, 0);
                }

                public CompletionStage<Result> result() {
                    return CompletableFuture.completedStage(Result.of(status));
                }

                public boolean cancel() {
                    return false;
                }
            }
        );
    }

    private final class EntryTicket implements Ticket {
        final Entry entry;

        EntryTicket(Entry entry) {
            this.entry = entry;
        }

        public UUID id() {
            return entry.request.requestId();
        }

        public TransferRequest request() {
            return entry.request;
        }

        public QueueView snapshot() {
            synchronized (TransferQueue.this) {
                return view(entry);
            }
        }

        public CompletionStage<Result> result() {
            return entry.result.minimalCompletionStage();
        }

        public boolean cancel() {
            synchronized (TransferQueue.this) {
                if (entry.state != State.WAITING) {
                    return false;
                }
                remove(entry);
                emit(entry, EventType.TERMINAL, ExitReason.CANCELLED, Result.of(Status.CANCELLED));
            }
            entry.result.complete(Result.of(Status.CANCELLED));
            drain(entry);
            return true;
        }
    }

    /** Remove a waiting membership. Caller owns completion outside the queue lock. */
    private void remove(Entry entry) {
        entry.route.waiting.remove(entry.request.player(), entry);
        members.remove(entry.request.player(), entry);
        expiry.remove(entry);
        notifications.remove(entry);
        entry.state = State.TERMINAL;
    }

    private QueueView view(Entry entry) {
        if (entry.state == State.TERMINAL) {
            return new QueueView(State.TERMINAL, 0, 0, entry.attempts);
        }
        int position = 0;
        if (entry.state == State.WAITING) {
            for (var e : entry.route.waiting.values()) {
                position++;
                if (e == entry) {
                    break;
                }
            }
        }
        return new QueueView(entry.state, position, entry.route.size(), entry.attempts);
    }

    private void schedulePending(Entry entry, long now) {
        if (observer == null) {
            return;
        }
        entry.pendingAt = now + entry.route.policy.pendingInterval().toNanos();
        notifications.add(entry);
    }

    private void emit(Entry entry, EventType type, ExitReason exit, Result value) {
        if (observer == null) {
            return;
        }
        if (type == EventType.PENDING && !entry.pendingQueued.compareAndSet(false, true)) {
            return;
        }
        entry.events.add(
            new QueueEvent(
                type,
                entry.request,
                view(entry),
                Optional.ofNullable(exit),
                Optional.ofNullable(value)
            )
        );
    }

    private void drain(Entry entry) {
        if (observer == null) {
            return;
        }
        do {
            if (!entry.draining.compareAndSet(false, true)) {
                return;
            }
            try {
                QueueEvent event;
                while ((event = entry.events.poll()) != null) {
                    try {
                        if (event.type() == EventType.PENDING) {
                            entry.pendingQueued.set(false);
                        }
                        observer.accept(event);
                    } catch (RuntimeException failure) {
                        try {
                            observerErrors.accept(failure);
                        } catch (RuntimeException ignored) {}
                    }
                }
            } finally {
                entry.draining.set(false);
            }
        } while (!entry.events.isEmpty());
    }

    private static ExitReason exit(Status status, boolean closed) {
        return switch (status) {
        case CANCELLED -> closed ? ExitReason.SHUTDOWN : ExitReason.CANCELLED;
        case PLAYER_OFFLINE -> ExitReason.PLAYER_QUIT;
        case SESSION_CHANGED -> ExitReason.SESSION_CHANGED;
        case EXPIRED -> ExitReason.EXPIRED;
        case CONNECTED, ALREADY_CONNECTED -> ExitReason.CONNECTED;
        case REQUESTED -> ExitReason.REQUEST_SENT;
        case UNCERTAIN -> ExitReason.UNCERTAIN;
        case FAILED -> ExitReason.FAILED;
        default -> ExitReason.REJECTED;
        };
    }

    private void tick() {
        var dispatch = new ArrayList<Entry>();
        var resolutions = new ArrayList<Resolution>();
        var pendingEvents = new ArrayList<Entry>();
        synchronized (this) {
            if (closed) {
                return;
            }
            long now = nano.getAsLong();
            while (!expiry.isEmpty() && now - expiry.first().deadline >= 0) {
                var entry = expiry.first();
                remove(entry);
                emit(entry, EventType.TERMINAL, ExitReason.EXPIRED, Result.of(Status.EXPIRED));
                resolutions.add(new Resolution(entry, Result.of(Status.EXPIRED)));
            }
            while (!notifications.isEmpty()
                && pendingEvents.size() < limits.maxDispatchPerTick()
                && now - notifications.first().pendingAt >= 0) {
                var waiting = notifications.pollFirst();
                emit(waiting, EventType.PENDING, null, null);
                pendingEvents.add(waiting);
                schedulePending(waiting, now);
            }
            int inactive = 0;
            while (!rotation.isEmpty()
                && inactive < rotation.size()
                && dispatch.size() < limits.maxDispatchPerTick()
                && inFlight < limits.maxInFlight()) {
                var route = rotation.removeFirst();
                route.refresh(now);
                if (route.size() == 0 && route.used == 0) {
                    routes.remove(route.target, route);
                    continue;
                }
                rotation.addLast(route);
                var entry = route.waiting.firstEntry();
                if (entry == null
                    || route.used >= route.policy.maxPerWindow()
                    || now - entry.getValue().due < 0) {
                    inactive++;
                    continue;
                }
                var next = entry.getValue();
                route.waiting.remove(entry.getKey());
                expiry.remove(next);
                notifications.remove(next);
                next.state = State.IN_FLIGHT;
                next.attempts++;
                route.used++;
                route.inFlight++;
                inFlight++;
                emit(next, EventType.ATTEMPT, null, null);
                dispatch.add(next);
                inactive = 0;
            }
        }
        for (var done : resolutions) {
            done.entry.result.complete(done.result);
            drain(done.entry);
        }
        pendingEvents.forEach(this::drain);
        for (int i = 0; i < dispatch.size(); i++) {
            try {
                drain(dispatch.get(i));
                startNative(dispatch.get(i));
            } catch (Error fatal) {
                for (int j = i + 1; j < dispatch.size(); j++) {
                    finished(dispatch.get(j), Result.of(Status.CANCELLED));
                }
                shutdown();
                throw fatal;
            }
        }
    }

    private void startNative(Entry entry) {
        try {
            boolean stop;
            synchronized (this) {
                stop = closed;
            }
            if (stop) {
                finished(entry, Result.of(Status.CANCELLED));
                return;
            }
            var session = players.find(entry.request.player()).map(PlayerSnapshot::session);
            if (!entry.request.matchesSession(session)) {
                finished(
                    entry,
                    Result.of(
                        session.isEmpty()
                            ? Status.PLAYER_OFFLINE
                            : Status.SESSION_CHANGED
                    )
                );
                return;
            }
            Objects.requireNonNull(
                delegate.transfer(entry.request),
                "Native transfer returned null"
            )
                .whenComplete(
                    (value, error) -> finished(
                        entry,
                        error == null && value != null
                            ? value
                            : Result.of(Status.FAILED)
                    )
                );
        } catch (RuntimeException error) {
            finished(entry, Result.of(Status.FAILED));
        } catch (Error error) {
            finished(entry, Result.of(Status.FAILED));
            throw error;
        }
    }

    private void finished(Entry entry, Result result) {
        Result terminal = result;
        boolean retry = false;
        synchronized (this) {
            if (entry.state != State.IN_FLIGHT) {
                return;
            }
            entry.route.inFlight--;
            inFlight--;
            long now = nano.getAsLong();
            long next = now + entry.route.policy.retryDelay().toNanos();
            if (!closed
                && entry.route.policy.retryable().contains(result.status())
                && entry.attempts < entry.route.policy.maxAttempts()) {
                if (next - entry.deadline < 0) {
                    entry.state = State.WAITING;
                    entry.due = next;
                    entry.route.waiting.put(entry.request.player(), entry);
                    expiry.add(entry);
                    schedulePending(entry, now);
                    emit(entry, EventType.RETRY_SCHEDULED, null, result);
                    retry = true;
                } else {
                    terminal = Result.of(Status.EXPIRED);
                }
            }
            if (!retry) {
                entry.state = State.TERMINAL;
                members.remove(entry.request.player(), entry);
                emit(entry, EventType.TERMINAL, exit(terminal.status(), closed), terminal);
            }
            notifyAll();
        }
        if (!retry) {
            entry.result.complete(terminal);
        }
        drain(entry);
    }

    public synchronized int size() {
        return members.size();
    }

    public synchronized int inFlight() {
        return inFlight;
    }

    public TimerSnapshot tickerState() {
        return ticker.snapshot();
    }

    public boolean cancel(PlayerId id) {
        Entry entry;
        synchronized (this) {
            entry = members.get(id);
            if (entry == null || entry.state != State.WAITING) {
                return false;
            }
            remove(entry);
            emit(entry, EventType.TERMINAL, ExitReason.CANCELLED, Result.of(Status.CANCELLED));
        }
        entry.result.complete(Result.of(Status.CANCELLED));
        drain(entry);
        return true;
    }

    public void shutdown() {
        List<Entry> waiting;
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            waiting = members.values().stream().filter(e -> e.state == State.WAITING).toList();
            waiting.forEach(
                entry -> {
                    remove(entry);
                    emit(
                        entry,
                        EventType.TERMINAL,
                        ExitReason.SHUTDOWN,
                        Result.of(Status.CANCELLED)
                    );
                }
            );
        }
        timers.shutdown();
        waiting.forEach(
            entry -> {
                entry.result.complete(Result.of(Status.CANCELLED));
                drain(entry);
            }
        );
    }

    @Override
    public void close() {
        shutdown();
        timers.close();
        synchronized (this) {
            long start = System.nanoTime(), budget = limits.shutdownTimeout().toNanos();
            while (inFlight > 0) {
                long left = budget - (System.nanoTime() - start);
                if (left <= 0) {
                    throw new IllegalStateException("Native transfers still outstanding");
                }
                try {
                    TimeUnit.NANOSECONDS.timedWait(this, left);
                } catch (InterruptedException failure) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(
                        "Interrupted draining queued transfers",
                        failure
                    );
                }
            }
            routes.clear();
            rotation.clear();
        }
    }
}
