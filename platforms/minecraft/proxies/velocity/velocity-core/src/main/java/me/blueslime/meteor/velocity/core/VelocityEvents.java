package me.blueslime.meteor.velocity.core;

import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.server.ServerRegisteredEvent;
import com.velocitypowered.api.event.proxy.server.ServerUnregisteredEvent;
import com.velocitypowered.api.proxy.ProxyServer;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.proxy.common.*;
import java.util.Objects;

/** Velocity native registry events are concurrent. Physical drain is part of feature quiescence. */
public final class VelocityEvents {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-events");

    private VelocityEvents() {}

    public static HostFeature feature(ProxyServer proxy, Object plugin) {
        Objects.requireNonNull(proxy);
        Objects.requireNonNull(plugin);
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final ProxyCallbackGate gate = new ProxyCallbackGate();
                final Listener listener = new Listener(gate, ctx);
                boolean registered;

                public void start() {
                    registered = true;
                    proxy.getEventManager().register(plugin, listener);
                }

                public void quiesce() throws Exception {
                    gate.seal();
                    if (registered) {
                        proxy.getEventManager().unregisterListener(plugin, listener);
                        registered = false;
                    }
                    if (!gate.awaitIdle(ctx.options().drainTimeout())) {
                        throw new IllegalStateException(
                            "Velocity registry callbacks still active"
                        );
                    }
                }

                public void close() throws Exception {
                    quiesce();
                }
            }
        );
    }

    public static final class Listener {
        private final ProxyCallbackGate gate;
        private final HostContext context;

        Listener(ProxyCallbackGate gate, HostContext context) {
            this.gate = gate;
            this.context = context;
        }

        @Subscribe
        public void registered(ServerRegisteredEvent event) {
            gate.dispatch(
                () -> context.events()
                    .publish(
                        new ProxyBackendEvent(
                            event.registeredServer()
                                .getServerInfo()
                                .getName(),
                            true
                        )
                    )
            );
        }

        @Subscribe
        public void unregistered(ServerUnregisteredEvent event) {
            gate.dispatch(
                () -> context.events()
                    .publish(
                        new ProxyBackendEvent(
                            event.unregisteredServer()
                                .getServerInfo()
                                .getName(),
                            false
                        )
                    )
            );
        }
    }
}
