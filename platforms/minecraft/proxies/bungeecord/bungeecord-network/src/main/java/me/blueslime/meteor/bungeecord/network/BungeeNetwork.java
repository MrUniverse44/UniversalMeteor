package me.blueslime.meteor.bungeecord.network;

import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.network.runtime.LocalNetwork;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.proxy.common.ProxyServerIds;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import net.md_5.bungee.api.plugin.Plugin;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.*;

/** Bungee's configured server map is reconciled on a bounded periodic async task, not ping. */
public final class BungeeNetwork {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bungee-network");

    public static HostFeature feature(Plugin plugin, int capacity, Duration interval) {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final LocalNetwork dir = new LocalNetwork(ctx.events(), capacity);
                final SchedulerScope tasks = ctx.scheduler().openScope(ID);
                me.blueslime.meteor.container.api.RegistrationHandle<BackendDirectory> registration;
                me.blueslime.meteor.container.api.RegistrationHandle<BackendDirectory.Mutable> mutable;

                private void refresh() {
                    var servers = Map.copyOf(plugin.getProxy().getServers());
                    var ids = new HashSet<me.blueslime.meteor.minecraft.model.ServerId>();
                    for (var n : servers.values()) {
                        if (n.getSocketAddress() instanceof InetSocketAddress a) {
                            var id = ProxyServerIds.fromNative(n.getName());
                            ids.add(id);
                            var endpoint = new ServerEndpoint(a.getHostString(), a.getPort());
                            var prior = dir.find(id);
                            if (prior.isEmpty()
                                || !prior.get()
                                    .backend()
                                    .endpoint()
                                    .equals(endpoint)) {
                                dir.register(
                                    new BackendDirectory.Backend(
                                        id,
                                        n.getName(),
                                        endpoint,
                                        UUID.randomUUID()
                                    )
                                );
                            }
                        }
                    }
                    for (var e : dir.snapshot().backends().values()) {
                        if (!ids.contains(e.backend().id())) {
                            dir.unregister(e.backend().id(), e.backend().incarnation());
                        }
                    }
                }

                public void start() {
                    registration = ctx.services().register(BackendDirectory.class, dir);
                    mutable = ctx.services()
                        .register(BackendDirectory.Mutable.class, dir);
                    refresh();
                    tasks.repeat(
                        ExecutionTarget.async(),
                        ScheduleDelay.wallTime(interval),
                        ScheduleDelay.wallTime(interval),
                        () -> {
                            try {
                                refresh();
                            } catch (RuntimeException e) {
                                ctx.logger()
                                    .error("Backend reconciliation failed", e);
                            }
                        }
                    );
                }

                public void quiesce() {
                    tasks.close();
                    dir.close();
                }

                public void close() {
                    quiesce();
                    if (mutable != null) {
                        mutable.close();
                    }
                    if (registration != null) {
                        registration.close();
                    }
                }
            }
        );
    }
}
