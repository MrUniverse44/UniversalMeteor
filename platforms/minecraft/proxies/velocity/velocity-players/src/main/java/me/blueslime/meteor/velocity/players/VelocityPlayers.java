package me.blueslime.meteor.velocity.players;

import com.velocitypowered.api.proxy.*;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.connection.*;
import com.velocitypowered.api.event.player.*;
import me.blueslime.meteor.proxy.common.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.players.runtime.LocalPlayers;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.time.Instant;
import java.util.*;

/** Proxy-local connected sessions. Old disconnects cannot remove replacement sessions. */
public final class VelocityPlayers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-players");

    public static HostFeature feature(ProxyServer proxy, Object plugin, int capacity) {
        return HostFeature.of(ID, ctx -> new Session(proxy, plugin, capacity, ctx));
    }

    public static final class Session implements HostFeature.Session, NativePlayerSessions {
        private record SessionId(
            Player nativePlayer,
            UUID token
        ) {}

        private final ProxyServer proxy;
        private final Object plugin;
        private final LocalPlayers directory;
        private final HostContext ctx;
        private final ProxyCallbackGate gate = new ProxyCallbackGate();
        private final Map<UUID, SessionId> sessions = new HashMap<>();
        private RegistrationHandle<PlayerDirectory> reg;
        private RegistrationHandle<NativePlayerSessions> nativeSessions;
        private boolean registered;

        Session(ProxyServer proxy, Object plugin, int capacity, HostContext ctx) {
            this.proxy = proxy;
            this.plugin = plugin;
            this.ctx = ctx;
            directory = new LocalPlayers(ctx.events(), capacity);
        }

        public void start() {
            reg = ctx.services().register(PlayerDirectory.class, directory);
            nativeSessions = ctx.services().register(NativePlayerSessions.class, this);
            registered = true;
            proxy.getEventManager().register(plugin, this);
            for (var p : proxy.getAllPlayers()) {
                gate.dispatch(() -> join(p));
            }
        }

        private PlayerSnapshot snapshot(Player player, UUID token) {
            return new PlayerSnapshot(
                new PlayerId(player.getUniqueId()),
                token,
                player.getUsername(),
                player.getCurrentServer()
                    .map(s -> ProxyServerIds.fromNative(s.getServerInfo().getName())),
                Optional.empty(),
                Objects.requireNonNullElse(player.getEffectiveLocale(), Locale.ROOT),
                Instant.now()
            );
        }

        private synchronized void join(Player p) {
            if (!p.isActive() || proxy.getPlayer(p.getUniqueId()).orElse(null) != p) {
                return;
            }
            var s = sessions.get(p.getUniqueId());
            if (s != null && s.nativePlayer() == p) {
                directory.update(snapshot(p, s.token()));
                return;
            }
            var replacement = new SessionId(p, UUID.randomUUID());
            sessions.put(p.getUniqueId(), replacement);
            try {
                directory.join(snapshot(p, replacement.token()));
            } catch (RuntimeException failure) {
                if (s == null) {
                    sessions.remove(p.getUniqueId(), replacement);
                } else {
                    sessions.put(p.getUniqueId(), s);
                }
                throw failure;
            }
        }

        private synchronized void update(Player p) {
            var s = sessions.get(p.getUniqueId());
            if (s != null && s.nativePlayer() == p && p.isActive()) {
                directory.update(snapshot(p, s.token()));
            }
        }

        private synchronized void leave(Player p) {
            var s = sessions.get(p.getUniqueId());
            if (s != null && s.nativePlayer() == p) {
                sessions.remove(p.getUniqueId());
                directory.leave(new PlayerId(p.getUniqueId()), s.token());
            }
        }

        @Override
        public synchronized Optional<UUID> sessionOf(Object handle) {
            if (!(handle instanceof Player p)) {
                return Optional.empty();
            }
            var bound = sessions.get(p.getUniqueId());
            return bound != null && bound.nativePlayer() == p
                ? Optional.of(bound.token())
                : Optional.empty();
        }

        @Subscribe
        public void login(PostLoginEvent event) {
            gate.dispatch(() -> join(event.getPlayer()));
        }

        @Subscribe
        public void connected(ServerPostConnectEvent event) {
            gate.dispatch(() -> update(event.getPlayer()));
        }

        @Subscribe
        public void settings(PlayerSettingsChangedEvent event) {
            gate.dispatch(() -> update(event.getPlayer()));
        }

        @Subscribe
        public void disconnected(DisconnectEvent event) {
            gate.dispatch(() -> leave(event.getPlayer()));
        }

        public void quiesce() throws Exception {
            gate.seal();
            if (registered) {
                proxy.getEventManager().unregisterListener(plugin, this);
                registered = false;
            }
            if (!gate.awaitIdle(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Player callbacks outstanding");
            }
            directory.close();
            synchronized (this) {
                sessions.clear();
            }
        }

        public void close() throws Exception {
            quiesce();
            if (nativeSessions != null) {
                nativeSessions.close();
            }
            if (reg != null) {
                reg.close();
            }
        }
    }
}
