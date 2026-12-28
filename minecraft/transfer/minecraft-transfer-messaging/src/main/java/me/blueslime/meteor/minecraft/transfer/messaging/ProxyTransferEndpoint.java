package me.blueslime.meteor.minecraft.transfer.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.transfer.api.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.*;

/**
 * Explicitly mounted proxy endpoint. Sender identity must be authenticated by the supplied bus.
 * source mapping and target authorization are mandatory. The proxy captures and revalidates its own
 * native session rather than trusting backend UUID alone.
 */
public final class ProxyTransferEndpoint implements AutoCloseable {
    public record Limits(
        int maxGrants,
        int maxLedger,
        int maxNative,
        Duration grantLifetime,
        Duration waitTimeout,
        Duration receiptRetention,
        Duration shutdownTimeout
    ) {
        public Limits {
            Objects.requireNonNull(grantLifetime);
            Objects.requireNonNull(waitTimeout);
            Objects.requireNonNull(receiptRetention);
            Objects.requireNonNull(shutdownTimeout);
            if (maxGrants < 1
                || maxLedger < 1
                || maxNative < 1
                || maxNative > maxLedger
                || grantLifetime.toMillis() < 100
                || grantLifetime.compareTo(Duration.ofMinutes(2)) > 0
                || waitTimeout.toMillis() < 100
                || waitTimeout.compareTo(Duration.ofMinutes(2)) > 0
                || receiptRetention.compareTo(Duration.ofMinutes(12)) < 0
                || receiptRetention.compareTo(Duration.ofDays(1)) > 0
                || shutdownTimeout.toMillis() < 100
                || shutdownTimeout.compareTo(Duration.ofMinutes(2)) > 0) {
                throw new IllegalArgumentException("Invalid proxy transfer limits");
            }
        }

        public static Limits defaults() {
            return new Limits(
                4096,
                8192,
                128,
                Duration.ofSeconds(15),
                Duration.ofSeconds(5),
                Duration.ofMinutes(15),
                Duration.ofSeconds(10)
            );
        }
    }

    private record Grant(
        NamespacedKey sender,
        TransferProtocol.GrantRequest request,
        UUID proxySession,
        long expires
    ) {}

    private record Key(
        NamespacedKey sender,
        UUID requestId
    ) {}

    private record Fingerprint(
        PlayerId player,
        ServerId source,
        UUID sourceSession,
        TransferRequest.Target target
    ) {}

    private static final class Operation {
        final Key key;
        final Fingerprint fingerprint;
        final UUID proxySession;
        final CompletableFuture<TransferService.Result> result = new CompletableFuture<>();
        long expires;
        final AtomicBoolean finished = new AtomicBoolean();

        Operation(Key key, Fingerprint fingerprint, UUID proxySession) {
            this.key = key;
            this.fingerprint = fingerprint;
            this.proxySession = proxySession;
        }
    }

    private final TransferService nativeTransfers;
    private final PlayerDirectory players;
    private final Function<NamespacedKey, Optional<ServerId>> sourceBySender;
    private final BiPredicate<NamespacedKey, TransferRequest.Target> targetPolicy;
    private final Limits limits;
    private final LinkedHashMap<UUID, Grant> grants = new LinkedHashMap<>();
    private final Map<Key, Operation> ledger = new HashMap<>();
    private final PriorityQueue<Operation> expired = new PriorityQueue<>(
        (a, b) -> Long.compare(a.expires - b.expires, 0)
    );
    private final MessageSubscription grantSub, moveSub, receiptSub;
    private boolean closed;
    private int outstanding;

    public ProxyTransferEndpoint(
        MessagingService bus,
        PlayerDirectory players,
        TransferService nativeTransfers,
        Function<NamespacedKey, Optional<ServerId>> sourceBySender,
        BiPredicate<NamespacedKey, TransferRequest.Target> targetPolicy,
        Limits limits
    ) {
        Objects.requireNonNull(bus);
        this.players = Objects.requireNonNull(players);
        this.nativeTransfers = Objects.requireNonNull(nativeTransfers);
        this.sourceBySender = Objects.requireNonNull(sourceBySender);
        this.targetPolicy = Objects.requireNonNull(targetPolicy);
        this.limits = Objects.requireNonNull(limits);
        grantSub = bus.respond(TransferProtocol.GRANT, this::grant);
        MessageSubscription move = null;
        try {
            move = bus.respond(TransferProtocol.MOVE, this::move);
            receiptSub = bus.respond(TransferProtocol.RECEIPT, this::receipt);
            moveSub = move;
        } catch (RuntimeException | Error failure) {
            if (move != null) {
                move.close();
            }
            grantSub.close();
            throw failure;
        }
    }

    private boolean sourceAllowed(NamespacedKey sender, ServerId source) {
        return sourceBySender.apply(sender).filter(source::equals).isPresent();
    }

    private Optional<PlayerSnapshot> present(PlayerId id, ServerId source) {
        return players.find(id).filter(p -> p.server().filter(source::equals).isPresent());
    }

    private static TransferProtocol.GrantReply denied(TransferService.Status status) {
        return new TransferProtocol.GrantReply(status, Optional.empty());
    }

    private TransferProtocol.GrantReply grant(
        MessageEnvelope envelope,
        TransferProtocol.GrantRequest request
    ) {
        if (!sourceAllowed(envelope.sender(), request.source())) {
            return denied(TransferService.Status.DENIED);
        }
        var player = present(request.player(), request.source());
        if (player.isEmpty()) {
            return denied(TransferService.Status.PLAYER_OFFLINE);
        }
        synchronized (this) {
            long now = System.nanoTime();
            prune(now);
            if (closed || grants.size() >= limits.maxGrants()) {
                return denied(TransferService.Status.BUSY);
            }
            var token = UUID.randomUUID();
            grants.put(
                token,
                new Grant(
                    envelope.sender(),
                    request,
                    player.orElseThrow().session(),
                    now + limits.grantLifetime().toNanos()
                )
            );
            return new TransferProtocol.GrantReply(
                TransferService.Status.REQUESTED,
                Optional.of(token)
            );
        }
    }

    private TransferProtocol.MoveReply move(
        MessageEnvelope envelope,
        TransferProtocol.MoveRequest request
    ) {
        var sender = envelope.sender();
        var key = new Key(sender, request.requestId());
        var fingerprint = new Fingerprint(
            request.player(),
            request.source(),
            request.sourceSession(),
            request.target()
        );
        if (!sourceAllowed(sender, request.source())
            || !targetPolicy.test(sender, request.target())) {
            return reply(request, TransferService.Status.DENIED, "Transfer route denied");
        }
        Operation operation;
        boolean start = false;
        synchronized (this) {
            long now = System.nanoTime();
            prune(now);
            operation = ledger.get(key);
            if (operation != null) {
                if (!operation.fingerprint.equals(fingerprint)) {
                    return reply(
                        request,
                        TransferService.Status.DENIED,
                        "Request ID reused with different transfer"
                    );
                }
            } else {
                if (closed
                    || outstanding >= limits.maxNative()
                    || ledger.size() >= limits.maxLedger()) {
                    return reply(request, TransferService.Status.BUSY, "Proxy transfer capacity");
                }
                var grant = grants.get(request.grant());
                if (grant == null
                    || !grant.sender.equals(sender)
                    || !grant.request.equals(
                        new TransferProtocol.GrantRequest(
                            request.player(),
                            request.source(),
                            request.sourceSession()
                        )
                    )) {
                    return reply(
                        request,
                        TransferService.Status.SESSION_CHANGED,
                        "Missing or expired session grant"
                    );
                }
                grants.remove(request.grant());
                operation = new Operation(key, fingerprint, grant.proxySession);
                ledger.put(key, operation);
                outstanding++;
                start = true;
            }
        }
        if (start) {
            dispatch(operation, request);
        }
        try {
            return new TransferProtocol.MoveReply(
                request.requestId(),
                operation.result.get(limits.waitTimeout().toNanos(), TimeUnit.NANOSECONDS)
            );
        } catch (TimeoutException e) {
            return reply(
                request,
                TransferService.Status.UNCERTAIN,
                "Native request still outstanding"
            );
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return reply(
                request,
                TransferService.Status.UNCERTAIN,
                "Waiting for native result interrupted"
            );
        } catch (ExecutionException e) {
            return reply(request, TransferService.Status.UNCERTAIN, "Native result unavailable");
        }
    }

    private Optional<TransferProtocol.MoveReply> receipt(
        MessageEnvelope envelope,
        TransferProtocol.ReceiptQuery query
    ) {
        var sender = envelope.sender();
        if (!sourceAllowed(sender, query.source()) || !targetPolicy.test(sender, query.target())) {
            return Optional.empty();
        }
        var key = new Key(sender, query.requestId());
        var fingerprint = new Fingerprint(
            query.player(),
            query.source(),
            query.sourceSession(),
            query.target()
        );
        synchronized (this) {
            prune(System.nanoTime());
            var operation = ledger.get(key);
            if (operation == null || !operation.fingerprint.equals(fingerprint)) {
                return Optional.empty();
            }
            var value = operation.result.getNow(
                new TransferService.Result(
                    TransferService.Status.UNCERTAIN,
                    "Native transfer result still pending"
                )
            );
            return Optional.of(new TransferProtocol.MoveReply(query.requestId(), value));
        }
    }

    private void dispatch(Operation operation, TransferProtocol.MoveRequest request) {
        var player = present(request.player(), request.source());
        if (player.isEmpty() || !player.orElseThrow().session().equals(operation.proxySession)) {
            finish(operation, TransferService.Result.of(TransferService.Status.SESSION_CHANGED));
            return;
        }
        var nativeRequest = new TransferRequest(
            request.player(),
            request.target(),
            Optional.of(operation.proxySession),
            request.requestId()
        );
        try {
            Objects.requireNonNull(nativeTransfers.transfer(nativeRequest))
                .whenComplete(
                    (result, error) -> finish(
                        operation,
                        error == null && result != null
                            ? result
                            : TransferService.Result.of(
                                TransferService.Status.UNCERTAIN
                            )
                    )
                );
        } catch (RuntimeException error) {
            finish(operation, TransferService.Result.of(TransferService.Status.UNCERTAIN));
        } catch (Error error) {
            finish(operation, TransferService.Result.of(TransferService.Status.UNCERTAIN));
            throw error;
        }
    }

    private void finish(Operation operation, TransferService.Result value) {
        if (!operation.finished.compareAndSet(false, true)) {
            return;
        }
        String detail = value.detail();
        if (detail.length() > 1024) {
            detail = detail.substring(0, 1024);
        }
        var result = new TransferService.Result(value.status(), detail);
        synchronized (this) {
            outstanding--;
            if (result.status() == TransferService.Status.BUSY) {
                ledger.remove(operation.key, operation);
            } else {
                operation.expires = System.nanoTime() + limits.receiptRetention().toNanos();
                expired.add(operation);
            }
            notifyAll();
        }
        operation.result.complete(result);
    }

    private void prune(long now) {
        while (!grants.isEmpty() && now - grants.firstEntry().getValue().expires >= 0) {
            grants.pollFirstEntry();
        }
        while (!expired.isEmpty() && now - expired.peek().expires >= 0) {
            var operation = expired.poll();
            ledger.remove(operation.key, operation);
        }
    }

    private static TransferProtocol.MoveReply reply(
        TransferProtocol.MoveRequest request,
        TransferService.Status status,
        String detail
    ) {
        return new TransferProtocol.MoveReply(
            request.requestId(),
            new TransferService.Result(status, detail)
        );
    }

    public synchronized int outstanding() {
        return outstanding;
    }

    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            grants.clear();
        }
        grantSub.close();
        moveSub.close();
        receiptSub.close();
        try {
            if (!grantSub.awaitIdle(limits.shutdownTimeout())
                || !moveSub.awaitIdle(limits.shutdownTimeout())
                || !receiptSub.awaitIdle(limits.shutdownTimeout())) {
                throw new IllegalStateException("Transfer RPC callbacks outstanding");
            }
            synchronized (this) {
                long start = System.nanoTime(), budget = limits.shutdownTimeout().toNanos();
                while (outstanding > 0) {
                    long left = budget - (System.nanoTime() - start);
                    if (left <= 0) {
                        throw new IllegalStateException("Native proxy transfers still outstanding");
                    }
                    TimeUnit.NANOSECONDS.timedWait(this, left);
                }
                ledger.clear();
                expired.clear();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted draining proxy transfers", e);
        }
    }
}
