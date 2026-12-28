package me.blueslime.meteor.bungeecord.transfer;

import me.blueslime.meteor.minecraft.transfer.api.*;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.minecraft.transfer.api.TransferService.*;
import me.blueslime.meteor.minecraft.transfer.runtime.TransferRuntime;
import me.blueslime.meteor.proxy.common.ProxyServerIds;
import me.blueslime.meteor.proxy.transfer.ProxyTransfers;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import net.md_5.bungee.api.ServerConnectRequest;
import net.md_5.bungee.api.event.ServerConnectEvent;
import net.md_5.bungee.api.plugin.Plugin;
import java.util.concurrent.*;

public final class BungeeTransfers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bungee-transfer");

    public static HostFeature feature(Plugin plugin, int capacity) {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final ProxyTransfers adapter = ProxyTransfers.withRequest(
                    id -> plugin.getProxy().getServers().values().stream()
                        .map(s -> s.getName())
                        .filter(
                            n -> ProxyServerIds
                                .fromNative(n)
                                .equals(id)
                        )
                        .findFirst(),
                    (request, name) -> {
                        var player = plugin.getProxy()
                            .getPlayer(
                                request.player().value()
                            );
                        if (player == null || !player.isConnected()) {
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
                                        )
                                    )
                            )) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.SESSION_CHANGED)
                            );
                        }
                        var server = plugin.getProxy().getServerInfo(name);
                        if (server == null) {
                            return CompletableFuture.completedStage(
                                Result.of(Status.UNKNOWN_SERVER)
                            );
                        }
                        var response = new CompletableFuture<Result>();
                        player.connect(
                            ServerConnectRequest.builder()
                                .target(server)
                                .reason(
                                    ServerConnectEvent.Reason.PLUGIN
                                )
                                .retry(false)
                                .connectTimeout(5000)
                                .callback(
                                    (r, e) -> response.complete(
                                        Result.of(
                                            e != null
                                                || r == null
                                                    ? Status.FAILED
                                                    : switch (r) {
                                                    case SUCCESS ->
                                                        Status.CONNECTED;
                                                    case ALREADY_CONNECTED ->
                                                        Status.ALREADY_CONNECTED;
                                                    case ALREADY_CONNECTING ->
                                                        Status.BUSY;
                                                    case EVENT_CANCEL ->
                                                        Status.DENIED;
                                                    case FAIL ->
                                                        Status.FAILED;
                                                    }
                                        )
                                    )
                                )
                                .build()
                        );
                        return response;
                    },
                    request -> CompletableFuture.completedStage(
                        Result.of(Status.UNSUPPORTED)
                    )
                );
                final TransferRuntime runtime = new TransferRuntime(
                    adapter,
                    capacity,
                    ctx.options().drainTimeout()
                );
                me.blueslime.meteor.container.api.RegistrationHandle<TransferService> registration;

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
