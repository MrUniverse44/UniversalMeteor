package me.blueslime.meteor.velocity.transfer;

import com.velocitypowered.api.proxy.*;
import me.blueslime.meteor.proxy.common.ProxyServerIds;
import me.blueslime.meteor.proxy.transfer.ProxyTransfers;
import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.transfer.runtime.TransferRuntime;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.net.InetSocketAddress;
import java.util.concurrent.*;

/**
 * Backend transfers report the actual native connection outcome. Direct client transfers only
 * report REQUESTED.
 */
public final class VelocityTransfers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-transfer");

    private VelocityTransfers() {}

    public static HostFeature feature(ProxyServer proxy, int capacity) {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final ProxyTransfers nativeAdapter = ProxyTransfers.withRequest(
                    id -> proxy.getAllServers().stream()
                        .map(s -> s.getServerInfo().getName())
                        .filter(
                            name -> ProxyServerIds
                                .fromNative(
                                    name
                                )
                                .equals(id)
                        )
                        .findFirst(),
                    (request, name) -> {
                        var player = proxy.getPlayer(request.player().value())
                            .filter(Player::isActive);
                        if (player.isEmpty()) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.PLAYER_OFFLINE)
                            );
                        }
                        if (request.expectedSession().isPresent()
                            && !request.matchesSession(
                                ctx.services()
                                    .find(
                                        NativePlayerSessions.class
                                    )
                                    .flatMap(
                                        s -> s.sessionOf(
                                            player
                                                .orElseThrow()
                                        )
                                    )
                            )) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.SESSION_CHANGED)
                            );
                        }
                        var server = proxy.getServer(name);
                        if (server.isEmpty()) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.UNKNOWN_SERVER)
                            );
                        }
                        return player.orElseThrow()
                            .createConnectionRequest(
                                server.orElseThrow()
                            )
                            .connect()
                            .thenApply(
                                r -> Result.of(
                                    switch (r
                                        .getStatus()) {
                                    case SUCCESS ->
                                        Status.CONNECTED;
                                    case ALREADY_CONNECTED ->
                                        Status.ALREADY_CONNECTED;
                                    case CONNECTION_IN_PROGRESS ->
                                        Status.BUSY;
                                    case CONNECTION_CANCELLED ->
                                        Status.DENIED;
                                    case SERVER_DISCONNECTED ->
                                        Status.FAILED;
                                    }
                                )
                            );
                    },
                    request -> {
                        var player = proxy.getPlayer(request.player().value())
                            .filter(Player::isActive);
                        if (player.isEmpty()) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.PLAYER_OFFLINE)
                            );
                        }
                        if (request.expectedSession().isPresent()
                            && !request.matchesSession(
                                ctx.services()
                                    .find(
                                        NativePlayerSessions.class
                                    )
                                    .flatMap(
                                        s -> s.sessionOf(
                                            player
                                                .orElseThrow()
                                        )
                                    )
                            )) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.SESSION_CHANGED)
                            );
                        }
                        var endpoint = ((TransferRequest.Direct) request.target())
                            .endpoint();
                        player.orElseThrow()
                            .transferToHost(
                                InetSocketAddress.createUnresolved(
                                    endpoint.host(),
                                    endpoint.port()
                                )
                            );
                        return CompletableFuture.completedStage(
                            Result.of(Status.REQUESTED)
                        );
                    }
                );
                final TransferRuntime runtime = new TransferRuntime(
                    nativeAdapter,
                    capacity,
                    ctx.options().drainTimeout()
                );
                RegistrationHandle<TransferService> registration;

                public void start() {
                    registration = ctx.services().register(TransferService.class, runtime);
                }

                public void quiesce() {
                    runtime.close();
                }

                public void close() {
                    quiesce();
                    if (registration != null) {
                        registration.close();
                    }
                }
            }
        );
    }
}
