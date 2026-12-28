package me.blueslime.meteor.minecraft.transfer.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.MessagingService;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.transfer.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Backend side of the optional proxy-confirmed transfer protocol. */
public final class DistributedTransferService implements TransferService {
    private final MessagingService bus;
    private final NamespacedKey proxy;
    private final ServerId source;
    private final PlayerDirectory players;
    private final Duration timeout;

    public DistributedTransferService(
        MessagingService bus,
        NamespacedKey proxy,
        ServerId source,
        PlayerDirectory players,
        Duration timeout
    ) {
        this.bus = Objects.requireNonNull(bus);
        this.proxy = Objects.requireNonNull(proxy);
        this.source = Objects.requireNonNull(source);
        this.players = Objects.requireNonNull(players);
        this.timeout = Objects.requireNonNull(timeout);
        if (timeout.toMillis() < 100
            || timeout.compareTo(Duration.ofMinutes(2)) > 0
            || !timeout.equals(Duration.ofMillis(timeout.toMillis()))) {
            throw new IllegalArgumentException("Transfer RPC timeout");
        }
    }

    @Override
    public CompletionStage<Result> transfer(TransferRequest request) {
        Objects.requireNonNull(request);
        var local = players.find(request.player())
            .filter(p -> p.server().filter(source::equals).isPresent());
        if (local.isEmpty()) {
            return CompletableFuture.completedStage(Result.of(Status.PLAYER_OFFLINE));
        }
        var token = local.orElseThrow().session();
        if (!request.matchesSession(Optional.of(token))) {
            return CompletableFuture.completedStage(Result.of(Status.SESSION_CHANGED));
        }
        var grantRequest = new TransferProtocol.GrantRequest(request.player(), source, token);
        final CompletionStage<TransferProtocol.GrantReply> grantStage;
        try {
            grantStage = bus.request(proxy, TransferProtocol.GRANT, grantRequest, timeout);
        } catch (RuntimeException error) {
            return CompletableFuture.completedStage(
                new Result(Status.BUSY, "Proxy session grant unavailable; move not requested")
            );
        }
        return grantStage
            .handle(
                (grant, error) -> {
                    if (error != null) {
                        return CompletableFuture.completedStage(
                            new Result(
                                Status.BUSY,
                                "Proxy session grant unavailable; move not requested"
                            )
                        );
                    }
                    if (grant.grant().isEmpty()) {
                        return CompletableFuture.completedStage(Result.of(grant.status()));
                    }
                    if (players.find(request.player())
                        .filter(
                            p -> p.session().equals(token)
                                && p.server()
                                    .filter(source::equals)
                                    .isPresent()
                        )
                        .isEmpty()) {
                        return CompletableFuture.completedStage(
                            Result.of(Status.SESSION_CHANGED)
                        );
                    }
                    var move = new TransferProtocol.MoveRequest(
                        request.requestId(),
                        request.player(),
                        source,
                        token,
                        grant.grant().orElseThrow(),
                        request.target()
                    );
                    try {
                        return bus.request(proxy, TransferProtocol.MOVE, move, timeout)
                            .handle(
                                (response, failure) -> {
                                    if (failure != null
                                        || response == null
                                        || !request.requestId()
                                            .equals(response.requestId())) {
                                        return new Result(
                                            Status.UNCERTAIN,
                                            "Proxy result not confirmed"
                                        );
                                    }
                                    return response.result();
                                }
                            );
                    } catch (RuntimeException failure) {
                        return CompletableFuture.completedStage(
                            new Result(Status.UNCERTAIN, "Proxy result not confirmed")
                        );
                    }
                }
            )
            .thenCompose(stage -> stage);
    }

    /**
     * Look up an earlier logical request without re-sending movement, even after the player left
     * the source.
     */
    public CompletionStage<Optional<TransferReceipt>> receipt(
        TransferRequest request,
        UUID originalSourceSession
    ) {
        Objects.requireNonNull(request);
        Objects.requireNonNull(originalSourceSession);
        var query = new TransferProtocol.ReceiptQuery(
            request.requestId(),
            request.player(),
            source,
            originalSourceSession,
            request.target()
        );
        return bus.request(proxy, TransferProtocol.RECEIPT, query, timeout)
            .thenApply(
                reply -> reply.filter(value -> value.requestId().equals(request.requestId()))
                    .map(
                        value -> TransferReceipt.of(
                            request.forSession(
                                originalSourceSession
                            ),
                            value.result()
                        )
                    )
            );
    }
}
