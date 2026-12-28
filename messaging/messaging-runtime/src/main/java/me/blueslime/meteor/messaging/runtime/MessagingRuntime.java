package me.blueslime.meteor.messaging.runtime;

import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.api.AcknowledgedMessageTransport.Disposition;
import me.blueslime.meteor.messaging.codec.MessageCodec;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.time.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.*;

/**
 * Bounded virtual-thread send/receive lanes, finite dedup, correlated replies and explicit
 * shutdown.
 */
public final class MessagingRuntime implements MessagingService {
    private record Route(
        NamespacedKey topic,
        int version
    ) {}

    private record DedupKey(
        NamespacedKey sender,
        UUID id
    ) {}

    private static final class Seen {
        final DedupKey key;
        final String fingerprint;
        final long expires, order;
        boolean running = true;
        MessageEnvelope reply;
        long replyBytes;

        Seen(DedupKey key, String fingerprint, long expires, long order) {
            this.key = key;
            this.fingerprint = fingerprint;
            this.expires = expires;
            this.order = order;
        }

        // Allocated only for a concurrent duplicate on an acknowledged transport.
        CompletableFuture<Disposition> duplicateWait;
    }

    private static final class Pending {
        final MessageEnvelope request;
        final CompletableFuture<MessageEnvelope> future = new CompletableFuture<>();
        final AtomicBoolean finishing = new AtomicBoolean();
        volatile TimerHandle timer;

        Pending(MessageEnvelope e) {
            request = e;
        }
    }

    /**
     * Only selected event routes consult the persistent inbox. Requests/replies keep their local
     * correlation/reply cache.
     */
    public record InboxBinding(
        EventInbox inbox,
        Predicate<MessageEnvelope> applies
    ) {
        public InboxBinding {
            Objects.requireNonNull(inbox);
            Objects.requireNonNull(applies);
        }
    }

    public record Stats(
        long received,
        long rejected,
        long malformed,
        long duplicates,
        long handlerFailures,
        long published,
        long publishFailures,
        int pending,
        int dedup,
        int subscriptions,
        long retainedWireBytes,
        long cachedReplyBytes
    ) {}

    private final boolean acknowledged;
    private final NamespacedKey node;
    private final MessageTransport transport;
    private final MessagingLimits limits;
    private final Clock clock;
    private final MessageCodec codec;
    private final Predicate<MessageEnvelope> access;
    private final Optional<InboxBinding> inbox;
    private final Consumer<Throwable> errors;
    private final TaskExecutor inbound, outbound, deadlineWorkers;
    private final TaskScope in, out;
    private final TimerScheduler timers;
    private final TimerScope deadlines;
    private final Map<Route, List<Registration>> listeners = new HashMap<>();
    private final Map<Route, Registration> responders = new HashMap<>();
    private final Map<DedupKey, Seen> dedup = new HashMap<>();
    // Only completed entries are indexed. Pressure eviction and expiration are O(log n).
    private final NavigableSet<Seen> completed = new TreeSet<>(
        (a, b) -> {
            int order = Long.compare(a.expires - b.expires, 0);
            return order != 0 ? order : Long.compare(a.order, b.order);
        }
    );
    private long dedupOrder;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final LongAdder received = new LongAdder(),
        rejected = new LongAdder(),
        malformed = new LongAdder(),
        duplicates = new LongAdder(),
        handlerFailures = new LongAdder(),
        published = new LongAdder(),
        publishFailures = new LongAdder();
    private volatile boolean closed;
    private final AtomicLong retainedWire = new AtomicLong();
    private long cachedReplyBytes;
    private static final long MAX_QUEUED_WIRE = 64L * 1024 * 1024,
        MAX_CACHED_REPLIES = 32L * 1024 * 1024;

    public static MessagingRuntime open(
        NamespacedKey node,
        MessageTransport transport,
        MessagingLimits limits
    )
        throws Exception {
        return open(node, transport, limits, Clock.systemUTC(), s -> true, e -> {});
    }

    public static MessagingRuntime open(
        NamespacedKey node,
        MessageTransport transport,
        MessagingLimits limits,
        Clock clock,
        Predicate<NamespacedKey> trusted,
        Consumer<Throwable> diagnostics
    )
        throws Exception {
        return openConfigured(node, transport, limits, clock, trusted, diagnostics, r -> {});
    }

    /**
     * Configure handlers before broker consumers start, so an existing durable backlog cannot race
     * registration.
     */
    public static MessagingRuntime openConfigured(
        NamespacedKey node,
        MessageTransport transport,
        MessagingLimits limits,
        Consumer<MessagingService> configure
    )
        throws Exception {
        return openConfigured(
            node,
            transport,
            limits,
            Clock.systemUTC(),
            s -> true,
            e -> {},
            configure
        );
    }

    public static MessagingRuntime openConfigured(
        NamespacedKey node,
        MessageTransport transport,
        MessagingLimits limits,
        Clock clock,
        Predicate<NamespacedKey> trusted,
        Consumer<Throwable> diagnostics,
        Consumer<MessagingService> configure
    )
        throws Exception {
        Objects.requireNonNull(trusted);
        return openAdvanced(
            node,
            transport,
            limits,
            clock,
            e -> trusted.test(e.sender()),
            Optional.empty(),
            diagnostics,
            configure
        );
    }

    /** Fine-grained route authorization and optional persistent per-event inbox. */
    public static MessagingRuntime openAdvanced(
        NamespacedKey node,
        MessageTransport transport,
        MessagingLimits limits,
        Clock clock,
        Predicate<MessageEnvelope> access,
        Optional<InboxBinding> inbox,
        Consumer<Throwable> diagnostics,
        Consumer<MessagingService> configure
    )
        throws Exception {
        Objects.requireNonNull(configure);
        var r = new MessagingRuntime(node, transport, limits, clock, access, inbox, diagnostics);
        try {
            configure.accept(r);
            if (transport instanceof AcknowledgedMessageTransport durable) {
                if (durable.recipient().filter(recipient -> !recipient.equals(node)).isPresent()) {
                    throw new IllegalArgumentException(
                        "Transport recipient does not match runtime node"
                    );
                }
                durable.startAcknowledged(r::receiveAcknowledged);
            } else {
                transport.start(r::receive);
            }
            return r;
        } catch (Exception | Error ex) {
            try {
                r.close();
            } catch (Throwable cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    private MessagingRuntime(
        NamespacedKey node,
        MessageTransport transport,
        MessagingLimits limits,
        Clock clock,
        Predicate<MessageEnvelope> access,
        Optional<InboxBinding> inbox,
        Consumer<Throwable> errors
    ) {
        this.node = Objects.requireNonNull(node);
        this.transport = Objects.requireNonNull(transport);
        acknowledged = transport instanceof AcknowledgedMessageTransport;
        this.limits = Objects.requireNonNull(limits);
        this.clock = Objects.requireNonNull(clock);
        this.access = Objects.requireNonNull(access);
        this.inbox = Objects.requireNonNull(inbox);
        this.errors = Objects.requireNonNull(errors);
        codec = new MessageCodec(
            Math.min(
                limits.maxBytes(),
                transport.wireLimit().orElse(limits.maxBytes())
            )
        );
        inbound = TaskExecutor.io(
            "messages-in",
            new TaskLimits(
                limits.parallelism(),
                limits.maxInbound(),
                limits.shutdownTimeout()
            )
        );
        outbound = TaskExecutor.io(
            "messages-out",
            new TaskLimits(
                limits.parallelism(),
                limits.maxOutbound(),
                limits.shutdownTimeout()
            )
        );
        deadlineWorkers = TaskExecutor.io(
            "messages-deadlines",
            new TaskLimits(
                Math.min(limits.maxPending() + limits.parallelism(), 32),
                Math.addExact(limits.maxPending() * 2, limits.maxInbound()),
                limits.shutdownTimeout()
            )
        );
        in = inbound.openScope(node.child("receive"));
        out = outbound.openScope(node.child("publish"));
        timers = new TimerScheduler(
            "message-timeout",
            deadlineWorkers,
            new TimerLimits(
                Math.addExact(limits.maxPending() * 2, limits.maxInbound()),
                limits.shutdownTimeout()
            )
        );
        deadlines = timers.openScope(node.child("timeouts"));
    }

    @Override
    public NamespacedKey node() {
        return node;
    }

    @Override
    public OptionalInt wireLimit() {
        return OptionalInt.of(codec.maxBytes());
    }

    private void checkOpen() {
        if (closed) {
            throw new RejectedExecutionException("Messaging closed");
        }
    }

    private void report(Throwable t) {
        try {
            errors.accept(t);
        } catch (RuntimeException ignored) {}
    }

    private boolean reserve(int bytes) {
        long current;
        do {
            current = retainedWire.get();
            if (bytes > MAX_QUEUED_WIRE - current) {
                return false;
            }
        } while (!retainedWire.compareAndSet(current, current + bytes));
        return true;
    }

    private void release(int bytes) {
        retainedWire.addAndGet(-bytes);
    }

    @Override
    public CompletionStage<MessageTransport.Receipt> publish(MessageEnvelope e) {
        try {
            checkOpen();
            if (!e.sender().equals(node)) {
                throw new IllegalArgumentException("Sender must be local node");
            }
            byte[] bytes = codec.encode(e);
            if (!reserve(bytes.length)) {
                throw new RejectedExecutionException("Messaging wire-byte limit");
            }
            try {
                return out.submit(
                    token -> {
                        Exception last = null;
                        for (int attempt = 0; attempt < limits.attempts(); attempt++) {
                            token.throwIfCancellationRequested();
                            if (e.expired(clock.instant())) {
                                throw new TimeoutException(
                                    "Message expired before publication"
                                );
                            }
                            try {
                                var receipt = Objects.requireNonNull(
                                    transport.publish(e, bytes)
                                );
                                published.increment();
                                return receipt;
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                                throw ex;
                            } catch (Exception ex) {
                                last = ex;
                                if (attempt + 1 < limits.attempts()) {
                                    long cap = Math.min(
                                        5000L,
                                        limits.initialBackoff().toMillis()
                                            * (1L << attempt)
                                    );
                                    if (cap > 0) {
                                        Thread.sleep(
                                            ThreadLocalRandom.current()
                                                .nextLong(
                                                    Math.max(1, cap / 2),
                                                    cap + 1
                                                )
                                        );
                                    }
                                }
                            }
                        }
                        publishFailures.increment();
                        throw new CompletionException(
                            "Publication failed; outcome may be uncertain",
                            last
                        );
                    }
                )
                    .result()
                    .whenComplete((r, error) -> release(bytes.length))
                    .thenApply(TaskResult::orThrow);
            } catch (RuntimeException | Error failure) {
                release(bytes.length);
                throw failure;
            }
        } catch (RuntimeException e1) {
            publishFailures.increment();
            return CompletableFuture.failedStage(e1);
        }
    }

    @Override
    public CompletionStage<MessageEnvelope> request(
        NamespacedKey target,
        NamespacedKey topic,
        int version,
        DataValue data,
        Duration timeout
    ) {
        final Pending p;
        try {
            var message = MessageEnvelope.request(
                node,
                target,
                topic,
                version,
                clock.instant(),
                timeout,
                data
            );
            p = new Pending(message);
            synchronized (this) {
                checkOpen();
                if (pending.size() >= limits.maxPending()) {
                    throw new RejectedExecutionException("Pending request limit");
                }
                pending.put(message.id(), p);
            }
            try {
                p.timer = deadlines.schedule(
                    timeout,
                    () -> finish(
                        p,
                        null,
                        new TimeoutException("Request timed out"),
                        false
                    )
                );
                if (p.future.isDone()) {
                    p.timer.cancel();
                }
            } catch (RuntimeException e) {
                finish(p, null, e);
                return p.future.minimalCompletionStage();
            }
            if (!p.future.isDone()) {
                publish(message)
                    .whenComplete(
                        (r, e) -> {
                            if (e != null) {
                                finish(p, null, e);
                            }
                        }
                    );
            }
            return p.future.minimalCompletionStage();
        } catch (RuntimeException ex) {
            return CompletableFuture.failedStage(ex);
        }
    }

    private void finish(Pending p, MessageEnvelope response, Throwable error) {
        finish(p, response, error, true);
    }

    private void finish(Pending p, MessageEnvelope response, Throwable error, boolean cancelTimer) {
        synchronized (this) {
            if (pending.get(p.request.id()) != p || !p.finishing.compareAndSet(false, true)) {
                return;
            }
        }
        try {
            var timer = p.timer;
            if (cancelTimer && timer != null) {
                timer.cancel();
            }
            if (error == null) {
                p.future.complete(response);
            } else {
                p.future.completeExceptionally(error);
            }
        } finally {
            synchronized (this) {
                pending.remove(p.request.id(), p);
            }
        }
    }

    private boolean receive(byte[] bytes) {
        return enqueue(bytes) != null;
    }

    private CompletionStage<Disposition> receiveAcknowledged(byte[] bytes) {
        if (bytes == null || bytes.length > codec.maxBytes()) {
            rejected.increment();
            return decision(Disposition.DISCARD);
        }
        var stage = enqueue(bytes);
        return stage == null ? decision(Disposition.DEFER) : stage;
    }

    private static CompletionStage<Disposition> decision(Disposition value) {
        return CompletableFuture.completedStage(value);
    }

    /**
     * Admission is bounded independently of broker prefetch. A durable transport retries rejected
     * work.
     */
    private CompletionStage<Disposition> enqueue(byte[] bytes) {
        if (closed || bytes == null || bytes.length > codec.maxBytes()) {
            rejected.increment();
            return null;
        }
        if (!reserve(bytes.length)) {
            rejected.increment();
            return null;
        }
        try {
            byte[] detached = bytes.clone();
            return in.submit(
                token -> {
                    token.throwIfCancellationRequested();
                    return handle(detached);
                }
            )
                .result()
                .whenComplete((r, e) -> release(detached.length))
                .thenCompose(TaskResult::orThrow)
                .exceptionally(
                    ex -> {
                        report(ex);
                        Throwable cause = ex instanceof CompletionException && ex.getCause() != null
                            ? ex.getCause()
                            : ex;
                        return cause instanceof CancellationException
                            || cause instanceof RejectedExecutionException
                                ? Disposition.DEFER
                                : Disposition.RETRY;
                    }
                );
        } catch (RuntimeException ex) {
            release(bytes.length);
            rejected.increment();
            return null;
        } catch (Error ex) {
            release(bytes.length);
            throw ex;
        }
    }

    private CompletionStage<Disposition> handle(byte[] bytes) {
        final MessageEnvelope e;
        try {
            e = codec.decode(bytes);
            if (!access.test(e)) {
                rejected.increment();
                return decision(Disposition.DISCARD);
            }
            Instant now = clock.instant();
            if (e.createdAt().isAfter(now.plus(limits.maxClockSkew())) || e.expired(now)) {
                rejected.increment();
                return decision(Disposition.DISCARD);
            }
        } catch (RuntimeException ex) {
            malformed.increment();
            report(ex);
            return decision(Disposition.DISCARD);
        }
        if (e.target().isPresent() && !node.equals(e.target().orElseThrow())) {
            return decision(Disposition.DISCARD);
        }
        received.increment();
        if (e.kind() == MessageEnvelope.Kind.REPLY || e.kind() == MessageEnvelope.Kind.ERROR) {
            Pending p;
            synchronized (this) {
                p = pending.get(e.correlation().orElseThrow());
            }
            if (p == null
                || p.request.target().filter(e.sender()::equals).isEmpty()
                || !p.request.topic().equals(e.topic())
                || p.request.version() != e.version()) {
                return decision(Disposition.DISCARD);
            }
            if (p.request.expired(clock.instant())) {
                finish(p, null, new TimeoutException("Request timed out"));
                return decision(Disposition.DISCARD);
            }
            finish(
                p,
                e.kind() == MessageEnvelope.Kind.REPLY ? e : null,
                e.kind() == MessageEnvelope.Kind.ERROR
                    ? new IllegalStateException("Remote request failed")
                    : null
            );
            return decision(Disposition.ACK);
        }
        var key = new DedupKey(e.sender(), e.id());
        Seen seen;
        MessageEnvelope cached = null;
        boolean owner;
        String fingerprint = fingerprint(bytes);
        synchronized (this) {
            long now = System.nanoTime();
            while (!completed.isEmpty() && now - completed.first().expires >= 0) {
                evict(completed.pollFirst());
            }
            seen = dedup.get(key);
            owner = seen == null;
            if (!owner) {
                if (!seen.fingerprint.equals(fingerprint)) {
                    rejected.increment();
                    return decision(Disposition.DISCARD);
                }
                duplicates.increment();
                if (seen.running) {
                    if (!acknowledged) {
                        return decision(Disposition.ACK);
                    }
                    if (seen.duplicateWait == null) {
                        seen.duplicateWait = new CompletableFuture<>();
                    }
                    return seen.duplicateWait.minimalCompletionStage();
                }
                cached = seen.reply;
            } else {
                if (dedup.size() >= limits.maxDedup() && !completed.isEmpty()) {
                    evict(completed.pollFirst());
                }
                if (dedup.size() >= limits.maxDedup()) {
                    rejected.increment();
                    return decision(Disposition.DEFER);
                }
                long remaining = Math.max(
                    0L,
                    Duration.between(clock.instant(), e.createdAt().plus(e.ttl()))
                        .toNanos()
                );
                long ttl = Math.max(limits.dedupTtl().toNanos(), remaining);
                seen = new Seen(key, fingerprint, now + ttl, ++dedupOrder);
                dedup.put(key, seen);
            }
        }
        if (!owner) {
            return cached != null && !cached.expired(clock.instant())
                ? publishReply(cached)
                : decision(Disposition.ACK);
        }
        EventInbox store = null;
        EventInbox.Lease lease = null;
        if (e.kind() == MessageEnvelope.Kind.EVENT && inbox.isPresent()) {
            try {
                var binding = inbox.orElseThrow();
                if (binding.applies().test(e)) {
                    store = binding.inbox();
                    var claim = store.acquire(
                        new EventInbox.Key(node, e.sender(), e.id()),
                        fingerprint
                    );
                    switch (claim.status()) {
                    case COMPLETED -> {
                        finishSeen(key, seen, Disposition.ACK, false);
                        duplicates.increment();
                        return decision(Disposition.ACK);
                    }
                    case BUSY -> {
                        finishSeen(key, seen, Disposition.DEFER, true);
                        return decision(Disposition.DEFER);
                    }
                    case CONFLICT -> {
                        finishSeen(key, seen, Disposition.DISCARD, true);
                        rejected.increment();
                        return decision(Disposition.DISCARD);
                    }
                    case ACQUIRED -> lease = claim.lease().orElseThrow();
                    }
                }
            } catch (RuntimeException error) {
                report(error);
                finishSeen(key, seen, Disposition.DEFER, true);
                return decision(Disposition.DEFER);
            }
        }
        TimerHandle renewal = null;
        if (lease != null) {
            try {
                var interval = store.renewalInterval();
                if (interval.isPresent()) {
                    var claimed = lease;
                    var ownerStore = store;
                    var every = interval.orElseThrow();
                    renewal = deadlines.repeat(
                        every,
                        every,
                        RepeatMode.FIXED_DELAY,
                        () -> {
                            try {
                                if (!ownerStore.renew(claimed)) {
                                    report(
                                        new IllegalStateException(
                                            "Inbox processing lease was superseded"
                                        )
                                    );
                                }
                            } catch (RuntimeException error) {
                                report(error);
                            }
                        }
                    );
                }
            } catch (RuntimeException error) {
                report(error);
                releaseClaim(store, lease);
                finishSeen(key, seen, Disposition.DEFER, true);
                return decision(Disposition.DEFER);
            }
        }
        MessageEnvelope response = null;
        boolean retry = false, complete = false;
        try {
            var route = new Route(e.topic(), e.version());
            if (e.kind() == MessageEnvelope.Kind.EVENT) {
                List<Registration> list;
                synchronized (this) {
                    list = List.copyOf(listeners.getOrDefault(route, List.of()));
                }
                for (var r : list) {
                    try {
                        r.invoke(e);
                    } catch (RuntimeException ex) {
                        handlerFailures.increment();
                        report(ex);
                        retry |= acknowledged || lease != null;
                    }
                }
            } else {
                Registration r;
                synchronized (this) {
                    r = responders.get(route);
                }
                try {
                    var value = r == null ? Optional.<DataValue>empty() : r.invoke(e);
                    response = value.isPresent()
                        ? e.reply(node, clock.instant(), value.get(), false)
                        : e.reply(
                            node,
                            clock.instant(),
                            DataValue.string("No responder"),
                            true
                        );
                } catch (RuntimeException ex) {
                    handlerFailures.increment();
                    report(ex);
                    response = e.reply(
                        node,
                        clock.instant(),
                        DataValue.string("Handler failed"),
                        true
                    );
                }
            }
            complete = true;
        } finally {
            if (renewal != null) {
                renewal.cancel();
            }
            long replyBytes = 0;
            if (response != null) {
                try {
                    replyBytes = codec.encode(response).length;
                } catch (RuntimeException ex) {
                    report(ex);
                    try {
                        response = e.reply(
                            node,
                            clock.instant(),
                            DataValue.string("Response exceeds wire limit"),
                            true
                        );
                        replyBytes = codec.encode(response).length;
                    } catch (RuntimeException tooSmall) {
                        report(tooSmall);
                        response = null;
                    }
                }
            }
            synchronized (this) {
                if (complete
                    && !retry
                    && response != null
                    && replyBytes <= MAX_CACHED_REPLIES - cachedReplyBytes) {
                    seen.reply = response;
                    seen.replyBytes = replyBytes;
                    cachedReplyBytes += replyBytes;
                }
            }
            if (!complete) {
                if (lease != null) {
                    releaseClaim(store, lease);
                }
                finishSeen(key, seen, Disposition.RETRY, true);
            }
        }
        if (retry) {
            if (lease != null) {
                releaseClaim(store, lease);
            }
            finishSeen(key, seen, Disposition.RETRY, true);
            return decision(Disposition.RETRY);
        }
        if (lease != null) {
            try {
                if (!store.complete(lease)) {
                    finishSeen(key, seen, Disposition.DEFER, true);
                    return decision(Disposition.DEFER);
                }
            } catch (RuntimeException error) {
                report(error);
                finishSeen(key, seen, Disposition.DEFER, true);
                return decision(Disposition.DEFER);
            }
        }
        boolean uncachedRequest = acknowledged && e.kind() == MessageEnvelope.Kind.REQUEST && seen.reply == null;
        var outcome = response == null ? decision(Disposition.ACK) : publishReply(response);
        final Seen ownedSeen = seen;
        return outcome.whenComplete(
            (result, error) -> finishSeen(
                key,
                ownedSeen,
                error == null ? result : Disposition.RETRY,
                uncachedRequest
            )
        );
    }

    private static String fingerprint(byte[] wire) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(wire));
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private void evict(Seen seen) {
        if (dedup.remove(seen.key, seen)) {
            cachedReplyBytes -= seen.replyBytes;
        }
    }

    private void releaseClaim(EventInbox store, EventInbox.Lease lease) {
        try {
            store.release(lease);
        } catch (RuntimeException error) {
            report(error);
        }
    }

    private void finishSeen(DedupKey key, Seen seen, Disposition outcome, boolean remove) {
        CompletableFuture<Disposition> duplicateWait;
        synchronized (this) {
            seen.running = false;
            if (remove) {
                evict(seen);
            } else if (dedup.get(key) == seen) {
                completed.add(seen);
            }
            duplicateWait = seen.duplicateWait;
            seen.duplicateWait = null;
        }
        if (duplicateWait != null) {
            duplicateWait.complete(outcome);
        }
    }

    private CompletionStage<Disposition> publishReply(MessageEnvelope response) {
        var publication = publish(response);
        if (!acknowledged) {
            return decision(Disposition.ACK);
        }
        return publication.handle((r, e) -> e == null ? Disposition.ACK : Disposition.RETRY);
    }

    @Override
    public MessageSubscription subscribe(
        NamespacedKey topic,
        int version,
        Consumer<MessageEnvelope> listener
    ) {
        Objects.requireNonNull(listener);
        return register(
            topic,
            version,
            e -> {
                listener.accept(e);
                return DataValue.nil();
            },
            false
        );
    }

    @Override
    public MessageSubscription respond(
        NamespacedKey topic,
        int version,
        Function<MessageEnvelope, DataValue> responder
    ) {
        return register(topic, version, responder, true);
    }

    private synchronized MessageSubscription register(
        NamespacedKey topic,
        int version,
        Function<MessageEnvelope, DataValue> body,
        boolean response
    ) {
        checkOpen();
        if (version < 1) {
            throw new IllegalArgumentException("Version");
        }
        Objects.requireNonNull(topic);
        Objects.requireNonNull(body);
        if (subscriptionCount() >= limits.maxSubscriptions()) {
            throw new RejectedExecutionException("Subscription limit");
        }
        var route = new Route(topic, version);
        var r = new Registration(route, body, response);
        if (response) {
            if (responders.putIfAbsent(route, r) != null) {
                throw new IllegalArgumentException("One responder per topic/version");
            }
        } else {
            listeners.computeIfAbsent(route, k -> new ArrayList<>()).add(r);
        }
        return r;
    }

    private int subscriptionCount() {
        return responders.size() + listeners.values().stream().mapToInt(List::size).sum();
    }

    public synchronized Stats stats() {
        return new Stats(
            received.sum(),
            rejected.sum(),
            malformed.sum(),
            duplicates.sum(),
            handlerFailures.sum(),
            published.sum(),
            publishFailures.sum(),
            pending.size(),
            dedup.size(),
            subscriptionCount(),
            retainedWire.get(),
            cachedReplyBytes
        );
    }

    private final class Registration implements MessageSubscription {
        final Route route;
        final Function<MessageEnvelope, DataValue> body;
        final boolean response;
        boolean active = true;
        int running;
        final Map<Thread, Integer> threads = new IdentityHashMap<>();

        Registration(Route r, Function<MessageEnvelope, DataValue> b, boolean response) {
            route = r;
            body = b;
            this.response = response;
        }

        Optional<DataValue> invoke(MessageEnvelope e) {
            synchronized (this) {
                if (!active) {
                    return Optional.empty();
                }
                running++;
                threads.merge(Thread.currentThread(), 1, Integer::sum);
            }
            try {
                return Optional.of(Objects.requireNonNull(body.apply(e), "Handler returned null"));
            } finally {
                synchronized (this) {
                    running--;
                    threads.computeIfPresent(
                        Thread.currentThread(),
                        (t, n) -> n == 1 ? null : n - 1
                    );
                    notifyAll();
                }
            }
        }

        public synchronized boolean active() {
            return active;
        }

        public void close() {
            synchronized (this) {
                active = false;
            }
            synchronized (MessagingRuntime.this) {
                if (response) {
                    responders.remove(route, this);
                } else {
                    var list = listeners.get(route);
                    if (list != null) {
                        list.remove(this);
                        if (list.isEmpty()) {
                            listeners.remove(route);
                        }
                    }
                }
            }
        }

        public synchronized boolean awaitIdle(Duration timeout) throws InterruptedException {
            if (threads.containsKey(Thread.currentThread())) {
                throw new IllegalStateException("Cannot await own handler");
            }
            long ns = timeout.toNanos(), start = System.nanoTime();
            if (ns < 0) {
                throw new IllegalArgumentException("Timeout");
            }
            while (running != 0) {
                long left = ns - (System.nanoTime() - start);
                if (left <= 0) {
                    return false;
                }
                TimeUnit.NANOSECONDS.timedWait(this, left);
            }
            return true;
        }
    }

    @Override
    public void close() {
        List<Registration> subs;
        List<Pending> waiting;
        synchronized (this) {
            closed = true;
            subs = new ArrayList<>(responders.values());
            listeners.values().forEach(subs::addAll);
            waiting = List.copyOf(pending.values());
        }
        subs.forEach(Registration::close);
        waiting.forEach(p -> finish(p, null, new CancellationException("Messaging closed")));
        in.shutdown();
        out.shutdown();
        deadlines.shutdown();
        RuntimeException failure = null;
        try {
            transport.close();
        } catch (Exception e) {
            failure = new IllegalStateException("Transport retirement failed", e);
        }
        for (AutoCloseable resource : List.of(in, out, deadlines, timers, inbound, outbound, deadlineWorkers)) {
            try {
                resource.close();
            } catch (Exception e) {
                if (failure == null) {
                    failure = new IllegalStateException("Messaging retirement failed", e);
                } else {
                    failure.addSuppressed(e);
                }
            }
        }
        synchronized (this) {
            dedup.clear();
            completed.clear();
            cachedReplyBytes = 0;
        }
        if (failure != null) {
            throw failure;
        }
    }
}
