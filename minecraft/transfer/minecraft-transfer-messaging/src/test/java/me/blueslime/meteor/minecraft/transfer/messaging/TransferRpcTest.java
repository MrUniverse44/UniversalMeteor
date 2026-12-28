package me.blueslime.meteor.minecraft.transfer.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.transfer.api.*;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static me.blueslime.meteor.minecraft.transfer.api.TransferService.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class TransferRpcTest {
    static final NamespacedKey BACKEND = NamespacedKey.parse("test:backend-node"),
        PROXY = NamespacedKey.parse("test:proxy"),
        UNTRUSTED = NamespacedKey.parse("test:other");
    static final ServerId SOURCE = new ServerId(NamespacedKey.parse("test:source")),
        DEST = new ServerId(NamespacedKey.parse("test:dest")),
        DENIED_TARGET = new ServerId(NamespacedKey.parse("test:denied"));
    static final TransferRequest.Target TARGET = new TransferRequest.Backend(DEST);
    static final ProxyTransferEndpoint.Limits LIMITS = new ProxyTransferEndpoint.Limits(
        16,
        32,
        4,
        Duration.ofSeconds(3),
        Duration.ofMillis(200),
        Duration.ofMinutes(12),
        Duration.ofSeconds(2)
    );

    static PlayerSnapshot row(PlayerId player, UUID session, ServerId server) {
        return new PlayerSnapshot(
            player,
            session,
            "Player",
            Optional.of(server),
            Optional.empty(),
            Locale.ROOT,
            Instant.now()
        );
    }

    static PlayerDirectory directory(AtomicReference<PlayerSnapshot> state) {
        return () -> {
            var p = state.get();
            return new PlayerDirectory.View(1, p == null ? Map.of() : Map.of(p.id(), p));
        };
    }

    static TransferService.Result result(CompletionStage<TransferService.Result> stage)
        throws Exception {
        return stage.toCompletableFuture().get(4, TimeUnit.SECONDS);
    }

    @Test
    void receiptAfterSourceDepartureAndNoDuplicateNativeEffect() throws Exception {
        var id = new PlayerId(UUID.randomUUID());
        var localSession = UUID.randomUUID();
        var proxySession = UUID.randomUUID();
        var local = new AtomicReference<>(row(id, localSession, SOURCE));
        var remote = new AtomicReference<>(row(id, proxySession, SOURCE));
        var calls = new AtomicInteger();
        try (var broker = new LocalBroker();
            var p = MessagingRuntime.open(
                PROXY,
                broker.endpoint("proxy"),
                MessagingLimits.defaults()
            );
            var b = MessagingRuntime.open(
                BACKEND,
                broker.endpoint("backend"),
                MessagingLimits.defaults()
            );
            var endpoint = new ProxyTransferEndpoint(
                p,
                directory(remote),
                request -> {
                    calls.incrementAndGet();
                    assertEquals(
                        Optional.of(proxySession),
                        request.expectedSession()
                    );
                    return CompletableFuture.completedStage(
                        TransferService.Result.of(CONNECTED)
                    );
                },
                sender -> sender.equals(BACKEND)
                    ? Optional.of(SOURCE)
                    : Optional.empty(),
                (sender, target) -> target.equals(TARGET),
                LIMITS
            )) {
            var client = new DistributedTransferService(
                b,
                PROXY,
                SOURCE,
                directory(local),
                Duration.ofSeconds(2)
            );
            var request = new TransferRequest(id, TARGET).forSession(localSession);
            assertEquals(CONNECTED, result(client.transfer(request)).status());
            assertEquals(CONNECTED, result(client.transfer(request)).status());
            assertEquals(1, calls.get());
            local.set(null);
            remote.set(row(id, proxySession, DEST));
            var receipt = client.receipt(request, localSession)
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS)
                .orElseThrow();
            assertEquals(request.requestId(), receipt.requestId());
            assertEquals(TransferReceipt.Evidence.CONNECTION_CONFIRMED, receipt.evidence());
            assertEquals(PLAYER_OFFLINE, result(client.transfer(request)).status());
        }
    }

    @Test
    void denyForeignSenderTargetAndStaleGrantAfterProxyReconnect() throws Exception {
        var id = new PlayerId(UUID.randomUUID());
        var localSession = UUID.randomUUID();
        var proxySession = UUID.randomUUID();
        var local = new AtomicReference<>(row(id, localSession, SOURCE));
        var remote = new AtomicReference<>(row(id, proxySession, SOURCE));
        var calls = new AtomicInteger();
        try (var broker = new LocalBroker();
            var p = MessagingRuntime.open(
                PROXY,
                broker.endpoint("proxy"),
                MessagingLimits.defaults()
            );
            var b = MessagingRuntime.open(
                BACKEND,
                broker.endpoint("backend"),
                MessagingLimits.defaults()
            );
            var c = MessagingRuntime.open(
                UNTRUSTED,
                broker.endpoint("other"),
                MessagingLimits.defaults()
            );
            var endpoint = new ProxyTransferEndpoint(
                p,
                directory(remote),
                request -> {
                    calls.incrementAndGet();
                    return CompletableFuture.completedStage(
                        TransferService.Result.of(CONNECTED)
                    );
                },
                sender -> sender.equals(BACKEND)
                    ? Optional.of(SOURCE)
                    : Optional.empty(),
                (sender, target) -> target.equals(TARGET),
                LIMITS
            )) {
            var grantRequest = new TransferProtocol.GrantRequest(id, SOURCE, localSession);
            var invalid = c.request(PROXY, TransferProtocol.GRANT, grantRequest, Duration.ofSeconds(2))
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);
            assertEquals(DENIED, invalid.status());
            var client = new DistributedTransferService(
                b,
                PROXY,
                SOURCE,
                directory(local),
                Duration.ofSeconds(2)
            );
            assertEquals(
                DENIED,
                result(
                    client.transfer(
                        new TransferRequest(
                            id,
                            new TransferRequest.Backend(DENIED_TARGET)
                        )
                    )
                )
                    .status()
            );
            var grant = b.request(PROXY, TransferProtocol.GRANT, grantRequest, Duration.ofSeconds(2))
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS)
                .grant()
                .orElseThrow();
            remote.set(row(id, UUID.randomUUID(), SOURCE));
            var move = new TransferProtocol.MoveRequest(
                UUID.randomUUID(),
                id,
                SOURCE,
                localSession,
                grant,
                TARGET
            );
            var moved = b.request(PROXY, TransferProtocol.MOVE, move, Duration.ofSeconds(2))
                .toCompletableFuture()
                .get(3, TimeUnit.SECONDS);
            assertEquals(SESSION_CHANGED, moved.result().status());
            assertEquals(0, calls.get());
        }
    }

    @Test
    void timeoutIsUncertainAndReceiptEventuallyConfirmsWithoutRetryingNative() throws Exception {
        var id = new PlayerId(UUID.randomUUID());
        var localSession = UUID.randomUUID();
        var local = new AtomicReference<>(row(id, localSession, SOURCE));
        var remote = new AtomicReference<>(row(id, UUID.randomUUID(), SOURCE));
        var nativeResult = new CompletableFuture<TransferService.Result>();
        var calls = new AtomicInteger();
        try (var broker = new LocalBroker();
            var p = MessagingRuntime.open(
                PROXY,
                broker.endpoint("proxy"),
                MessagingLimits.defaults()
            );
            var b = MessagingRuntime.open(
                BACKEND,
                broker.endpoint("backend"),
                MessagingLimits.defaults()
            );
            var endpoint = new ProxyTransferEndpoint(
                p,
                directory(remote),
                request -> {
                    calls.incrementAndGet();
                    return nativeResult;
                },
                sender -> Optional.of(SOURCE),
                (sender, target) -> true,
                LIMITS
            )) {
            var client = new DistributedTransferService(
                b,
                PROXY,
                SOURCE,
                directory(local),
                Duration.ofSeconds(2)
            );
            var request = new TransferRequest(id, TARGET).forSession(localSession);
            try {
                assertEquals(UNCERTAIN, result(client.transfer(request)).status());
                assertEquals(
                    TransferReceipt.Evidence.OUTCOME_UNCERTAIN,
                    client.receipt(request, localSession)
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS)
                        .orElseThrow()
                        .evidence()
                );
            } finally {
                nativeResult.complete(TransferService.Result.of(CONNECTED));
            }
            assertEquals(
                TransferReceipt.Evidence.CONNECTION_CONFIRMED,
                client.receipt(request, localSession)
                    .toCompletableFuture()
                    .get(3, TimeUnit.SECONDS)
                    .orElseThrow()
                    .evidence()
            );
            assertEquals(1, calls.get());
        }
    }
}
