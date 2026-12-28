package me.blueslime.meteor.folia.adapter;

import me.blueslime.meteor.folia.scheduler.FoliaNativePort;
import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.transfer.runtime.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/**
 * Direct transfers and opt-in proxy plugin messages execute on the bound player's region/entity
 * lane.
 */
public final class FoliaTransfers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:folia-transfer");

    private FoliaTransfers() {}

    public static HostFeature feature(FoliaNativePort port, int capacity) {
        return create(port, capacity, null, null);
    }

    public static HostFeature featureWithProxyMessages(
        Plugin plugin,
        FoliaNativePort port,
        int capacity,
        Function<ServerId, Optional<String>> backendNames
    ) {
        return create(
            port,
            capacity,
            Objects.requireNonNull(plugin),
            Objects.requireNonNull(backendNames)
        );
    }

    private static HostFeature create(
        FoliaNativePort port,
        int capacity,
        Plugin plugin,
        Function<ServerId, Optional<String>> backendNames
    ) {
        Objects.requireNonNull(port);
        if (capacity < 1) {
            throw new IllegalArgumentException("Capacity");
        }
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final SchedulerScope scope = ctx.scheduler().openScope(ID);
                final TransferRuntime runtime = new TransferRuntime(
                    request -> {
                        if (request.target() instanceof TransferRequest.Backend
                            && backendNames == null) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.UNSUPPORTED)
                            );
                        }
                        return scope.submit(
                            ExecutionTarget.entity(
                                request.player().value()
                            ),
                            token -> {
                                token.checkpoint();
                                var player = port.ownedEntity(
                                    request.player()
                                        .value()
                                )
                                    .filter(
                                        Player.class::isInstance
                                    )
                                    .map(
                                        Player.class::cast
                                    );
                                if (player.isEmpty()
                                    || !player.orElseThrow()
                                        .isOnline()) {
                                    return Result.of(
                                        Status.PLAYER_OFFLINE
                                    );
                                }
                                var nativePlayer = player.orElseThrow();
                                if (request.expectedSession()
                                    .isPresent()
                                    && !request
                                        .matchesSession(
                                            ctx.services()
                                                .find(
                                                    NativePlayerSessions.class
                                                )
                                                .flatMap(
                                                    s -> s
                                                        .sessionOf(
                                                            nativePlayer
                                                        )
                                                )
                                        )) {
                                    return Result.of(
                                        Status.SESSION_CHANGED
                                    );
                                }
                                return switch (request
                                    .target()) {
                                case TransferRequest.Direct direct -> {
                                    nativePlayer.transfer(
                                        direct.endpoint()
                                            .host(),
                                        direct.endpoint()
                                            .port()
                                    );
                                    yield Result.of(
                                        Status.REQUESTED
                                    );
                                }
                                case TransferRequest.Backend backend -> {
                                    var name = backendNames
                                        .apply(
                                            backend
                                                .server()
                                        );
                                    if (name.isEmpty()) {
                                        yield Result.of(
                                            Status.UNKNOWN_SERVER
                                        );
                                    }
                                    nativePlayer
                                        .sendPluginMessage(
                                            plugin,
                                            LegacyProxyConnect.CHANNEL,
                                            LegacyProxyConnect
                                                .payload(
                                                    name
                                                        .orElseThrow()
                                                )
                                        );
                                    yield Result.of(
                                        Status.REQUESTED
                                    );
                                }
                                };
                            }
                        )
                            .result();
                    },
                    capacity,
                    ctx.options().drainTimeout()
                );
                me.blueslime.meteor.container.api.RegistrationHandle<TransferService> reg;
                boolean channelOwned;

                public void start() {
                    if (backendNames != null) {
                        var messenger = plugin.getServer().getMessenger();
                        if (!messenger.isOutgoingChannelRegistered(
                            plugin,
                            LegacyProxyConnect.CHANNEL
                        )) {
                            messenger.registerOutgoingPluginChannel(
                                plugin,
                                LegacyProxyConnect.CHANNEL
                            );
                            channelOwned = true;
                        }
                    }
                    reg = ctx.services().register(TransferService.class, runtime);
                }

                public void quiesce() {
                    runtime.shutdown();
                    scope.close();
                    runtime.close();
                }

                public void close() {
                    try {
                        quiesce();
                    } finally {
                        if (reg != null) {
                            reg.close();
                        }
                        if (channelOwned) {
                            plugin.getServer()
                                .getMessenger()
                                .unregisterOutgoingPluginChannel(
                                    plugin,
                                    LegacyProxyConnect.CHANNEL
                                );
                            channelOwned = false;
                        }
                    }
                }
            },
            FoliaPresence.ID
        );
    }
}
