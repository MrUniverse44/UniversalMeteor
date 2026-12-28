package me.blueslime.meteor.velocity.network;

import com.velocitypowered.api.proxy.*;
import com.velocitypowered.api.proxy.server.RegisteredServer;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.server.*;
import me.blueslime.meteor.proxy.common.*;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.network.runtime.LocalNetwork;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.util.*;

/** Current native backend registry. Keeps exact configured backend names and incarnation tokens. */
public final class VelocityNetwork {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-network");
    public static final NamespacedKey PROBES = NamespacedKey.parse("meteor:velocity-network-probes");

    /** On-demand configured backend probes. None are issued by simply starting the host. */
    public static HostFeature probes(int protocol, int capacity, java.time.Duration timeout) {
        if (capacity < 1
            || timeout == null
            || timeout.toMillis() < 1
            || timeout.toMillis() > 30000) {
            throw new IllegalArgumentException("Invalid probe limits");
        }
        return HostFeature.of(
            PROBES,
            ctx -> new HostFeature.Session() {
                final me.blueslime.meteor.minecraft.status.client.StatusClient client = new me.blueslime.meteor.minecraft.status.client.StatusClient(
                    ctx.io(),
                    PROBES,
                    timeout
                );
                final me.blueslime.meteor.minecraft.network.probe.NetworkProbe probe = new me.blueslime.meteor.minecraft.network.probe.NetworkProbe(
                    client,
                    ctx.services().require(BackendDirectory.Mutable.class),
                    protocol,
                    capacity
                );
                me.blueslime.meteor.container.api.RegistrationHandle<me.blueslime.meteor.minecraft.network.probe.NetworkProbe> registration;

                public void start() {
                    registration = ctx.services()
                        .register(
                            me.blueslime.meteor.minecraft.network.probe.NetworkProbe.class,
                            probe
                        );
                }

                public void quiesce() throws Exception {
                    probe.close();
                    client.close();
                    if (!probe.awaitIdle(ctx.options().drainTimeout())) {
                        throw new IllegalStateException("Network probes still active");
                    }
                }

                public void close() throws Exception {
                    quiesce();
                    if (registration != null) {
                        registration.close();
                    }
                }
            },
            ID
        );
    }

    public static HostFeature feature(ProxyServer proxy, Object plugin, int capacity) {
        return HostFeature.of(ID, ctx -> new Session(proxy, plugin, capacity, ctx));
    }

    public static final class Session implements HostFeature.Session {
        private record Native(
            RegisteredServer server,
            BackendDirectory.Backend backend
        ) {}

        private final ProxyServer proxy;
        private final Object plugin;
        private final HostContext ctx;
        private final LocalNetwork directory;
        private final ProxyCallbackGate gate = new ProxyCallbackGate();
        private final Map<String, Native> nativeServers = new HashMap<>();
        private RegistrationHandle<BackendDirectory> read;
        private RegistrationHandle<BackendDirectory.Mutable> write;
        private boolean registered;

        Session(ProxyServer proxy, Object plugin, int capacity, HostContext ctx) {
            this.proxy = proxy;
            this.plugin = plugin;
            this.ctx = ctx;
            directory = new LocalNetwork(ctx.events(), capacity);
        }

        public void start() {
            read = ctx.services().register(BackendDirectory.class, directory);
            write = ctx.services().register(BackendDirectory.Mutable.class, directory);
            registered = true;
            proxy.getEventManager().register(plugin, this);
            for (var server : proxy.getAllServers()) {
                gate.dispatch(() -> register(server));
            }
        }

        private synchronized void register(RegisteredServer server) {
            var info = server.getServerInfo();
            String name = info.getName();
            if (proxy.getServer(name).orElse(null) != server) {
                return;
            }
            var prior = nativeServers.get(name);
            if (prior != null && prior.server() == server) {
                return;
            }
            var address = info.getAddress();
            var backend = new BackendDirectory.Backend(
                ProxyServerIds.fromNative(name),
                name,
                new ServerEndpoint(address.getHostString(), address.getPort()),
                UUID.randomUUID()
            );
            directory.register(backend);
            nativeServers.put(name, new Native(server, backend));
        }

        private synchronized void unregister(RegisteredServer server) {
            String name = server.getServerInfo().getName();
            var prior = nativeServers.get(name);
            if (prior != null && prior.server() == server) {
                nativeServers.remove(name);
                directory.unregister(prior.backend().id(), prior.backend().incarnation());
            }
        }

        @Subscribe
        public void added(ServerRegisteredEvent e) {
            gate.dispatch(() -> register(e.registeredServer()));
        }

        @Subscribe
        public void removed(ServerUnregisteredEvent e) {
            gate.dispatch(() -> unregister(e.unregisteredServer()));
        }

        public void quiesce() throws Exception {
            gate.seal();
            if (registered) {
                proxy.getEventManager().unregisterListener(plugin, this);
                registered = false;
            }
            if (!gate.awaitIdle(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Network callbacks outstanding");
            }
            directory.close();
            nativeServers.clear();
        }

        public void close() throws Exception {
            quiesce();
            if (write != null) {
                write.close();
            }
            if (read != null) {
                read.close();
            }
        }
    }
}
