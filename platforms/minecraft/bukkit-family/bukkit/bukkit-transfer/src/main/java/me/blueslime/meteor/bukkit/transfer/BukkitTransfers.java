package me.blueslime.meteor.bukkit.transfer;

import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.transfer.runtime.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.plugin.Plugin;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;

/** Classic Bukkit 1.20.5+ direct transfers, with explicit optional proxy plugin messaging. */
public final class BukkitTransfers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-transfer");

    private BukkitTransfers() {}

    public static HostFeature feature(Plugin plugin, int capacity) {
        return create(plugin, capacity, null);
    }

    /**
     * Enable only on a trusted proxy network configured to accept the BungeeCord Connect channel.
     */
    public static HostFeature featureWithProxyMessages(
        Plugin plugin,
        int capacity,
        Function<ServerId, Optional<String>> backendNames
    ) {
        return create(plugin, capacity, Objects.requireNonNull(backendNames));
    }

    private static HostFeature create(
        Plugin plugin,
        int capacity,
        Function<ServerId, Optional<String>> backendNames
    ) {
        Objects.requireNonNull(plugin);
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
                        try {
                            return scope.submit(
                                ExecutionTarget.global(),
                                token -> {
                                    token.checkpoint();
                                    var player = plugin.getServer()
                                        .getPlayer(
                                            request.player()
                                                .value()
                                        );
                                    if (player == null
                                        || !player
                                            .isOnline()) {
                                        return Result.of(
                                            Status.PLAYER_OFFLINE
                                        );
                                    }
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
                                                                player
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
                                        player.transfer(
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
                                        if (name
                                            .isEmpty()) {
                                            yield Result.of(
                                                Status.UNKNOWN_SERVER
                                            );
                                        }
                                        player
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
                        } catch (RuntimeException e) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.FAILED)
                            );
                        }
                    },
                    capacity,
                    ctx.options().drainTimeout()
                );
                RegistrationHandle<TransferService> registration;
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
                    registration = ctx.services().register(TransferService.class, runtime);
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
                        if (registration != null) {
                            registration.close();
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
            }
        );
    }
}
