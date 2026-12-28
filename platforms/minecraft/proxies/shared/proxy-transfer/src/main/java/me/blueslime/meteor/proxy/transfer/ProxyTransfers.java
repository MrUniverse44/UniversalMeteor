package me.blueslime.meteor.proxy.transfer;

import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.model.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** Shared backend routing policy. Native implementation owns connection and final outcome. */
public final class ProxyTransfers implements TransferService {
    @FunctionalInterface
    public interface Connect {
        CompletionStage<Result> connect(PlayerId player, String exactBackendName);
    }

    @FunctionalInterface
    public interface RequestConnect {
        CompletionStage<Result> connect(TransferRequest request, String exactBackendName);
    }

    private final Function<ServerId, Optional<String>> names;
    private final RequestConnect connector;
    private final TransferService direct;

    public ProxyTransfers(
        Function<ServerId, Optional<String>> names,
        Connect connector,
        TransferService direct
    ) {
        this(names, legacyConnector(connector), direct);
    }

    private static RequestConnect legacyConnector(Connect connector) {
        Objects.requireNonNull(connector);
        return (request, name) -> request.expectedSession().isPresent()
            ? CompletableFuture.completedStage(Result.of(Status.SESSION_CHANGED))
            : connector.connect(request.player(), name);
    }

    private ProxyTransfers(
        Function<ServerId, Optional<String>> names,
        RequestConnect connector,
        TransferService direct
    ) {
        this.names = Objects.requireNonNull(names);
        this.connector = Objects.requireNonNull(connector);
        this.direct = Objects.requireNonNull(direct);
    }

    public static ProxyTransfers withRequest(
        Function<ServerId, Optional<String>> names,
        RequestConnect connector,
        TransferService direct
    ) {
        return new ProxyTransfers(names, connector, direct);
    }

    public CompletionStage<Result> transfer(TransferRequest request) {
        return switch (request.target()) {
        case TransferRequest.Backend b ->
            names.apply(b.server())
                .map(name -> connector.connect(request, name))
                .orElseGet(
                    () -> CompletableFuture.completedStage(
                        Result.of(Status.UNKNOWN_SERVER)
                    )
                );
        case TransferRequest.Direct d -> direct.transfer(request);
        };
    }
}
