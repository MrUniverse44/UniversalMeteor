package me.blueslime.meteor.bungeecord.players;

import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.players.runtime.LocalPlayers;
import me.blueslime.meteor.proxy.common.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.event.*;
import net.md_5.bungee.api.plugin.*;
import net.md_5.bungee.event.EventHandler;
import java.time.Instant;
import java.util.*;

public final class BungeePlayers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bungee-players");

    public static HostFeature feature(Plugin plugin, int capacity) {
        return HostFeature.of(ID, ctx -> new Session(plugin, capacity, ctx));
    }

    public static final class Session
        implements HostFeature.Session, Listener, NativePlayerSessions {
        record Native(
            ProxiedPlayer player,
            UUID token
        ) {}

        final Plugin plugin;
        final HostContext ctx;
        final LocalPlayers dir;
        final ProxyCallbackGate gate = new ProxyCallbackGate();
        final Map<UUID, Native> sessions = new HashMap<>();
        me.blueslime.meteor.container.api.RegistrationHandle<PlayerDirectory> registration;
        me.blueslime.meteor.container.api.RegistrationHandle<NativePlayerSessions> nativeSessions;

        Session(Plugin plugin, int capacity, HostContext ctx) {
            this.plugin = plugin;
            this.ctx = ctx;
            dir = new LocalPlayers(ctx.events(), capacity);
        }

        public void start() {
            registration = ctx.services().register(PlayerDirectory.class, dir);
            nativeSessions = ctx.services().register(NativePlayerSessions.class, this);
            plugin.getProxy().getPluginManager().registerListener(plugin, this);
            for (var p : plugin.getProxy().getPlayers()) {
                gate.dispatch(() -> join(p));
            }
        }

        PlayerSnapshot snapshot(
            ProxiedPlayer p,
            UUID token,
            net.md_5.bungee.api.connection.Server server
        ) {
            return new PlayerSnapshot(
                new PlayerId(p.getUniqueId()),
                token,
                p.getName(),
                Optional.ofNullable(server)
                    .map(s -> ProxyServerIds.fromNative(s.getInfo().getName())),
                Optional.empty(),
                Objects.requireNonNullElse(p.getLocale(), Locale.ROOT),
                Instant.now()
            );
        }

        synchronized void join(ProxiedPlayer p) {
            if (!p.isConnected() || plugin.getProxy().getPlayer(p.getUniqueId()) != p) {
                return;
            }
            var prior = sessions.get(p.getUniqueId());
            if (prior != null && prior.player() == p) {
                return;
            }
            var n = new Native(p, UUID.randomUUID());
            sessions.put(p.getUniqueId(), n);
            try {
                dir.join(snapshot(p, n.token(), p.getServer()));
            } catch (RuntimeException failure) {
                if (prior == null) {
                    sessions.remove(p.getUniqueId(), n);
                } else {
                    sessions.put(p.getUniqueId(), prior);
                }
                throw failure;
            }
        }

        synchronized void update(ProxiedPlayer p, net.md_5.bungee.api.connection.Server server) {
            var n = sessions.get(p.getUniqueId());
            if (n != null && n.player() == p) {
                dir.update(snapshot(p, n.token(), server));
            }
        }

        synchronized void leave(ProxiedPlayer p) {
            var n = sessions.get(p.getUniqueId());
            if (n != null && n.player() == p) {
                sessions.remove(p.getUniqueId());
                dir.leave(new PlayerId(p.getUniqueId()), n.token());
            }
        }

        @Override
        public synchronized Optional<UUID> sessionOf(Object handle) {
            if (!(handle instanceof ProxiedPlayer p)) {
                return Optional.empty();
            }
            var bound = sessions.get(p.getUniqueId());
            return bound != null && bound.player() == p
                ? Optional.of(bound.token())
                : Optional.empty();
        }

        @EventHandler
        public void join(PostLoginEvent e) {
            gate.dispatch(() -> join(e.getPlayer()));
        }

        @EventHandler
        public void connect(ServerConnectedEvent e) {
            gate.dispatch(() -> update(e.getPlayer(), e.getServer()));
        }

        @EventHandler
        public void quit(PlayerDisconnectEvent e) {
            gate.dispatch(() -> leave(e.getPlayer()));
        }

        public void quiesce() throws Exception {
            gate.seal();
            plugin.getProxy().getPluginManager().unregisterListener(this);
            if (!gate.awaitIdle(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Native player callbacks outstanding");
            }
            dir.close();
            synchronized (this) {
                sessions.clear();
            }
        }

        public void close() throws Exception {
            quiesce();
            if (nativeSessions != null) {
                nativeSessions.close();
            }
            if (registration != null) {
                registration.close();
            }
        }
    }
}
