package me.blueslime.meteor.bukkit.players;

import me.blueslime.meteor.bukkit.core.BukkitModels;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.players.runtime.LocalPlayers;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;
import java.time.Instant;
import java.util.*;

/**
 * Classic main-thread presence events. Position is sampled at join/world/locale or explicit
 * refresh, not live tracking.
 */
public final class BukkitPlayers {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-players");

    private BukkitPlayers() {}

    public interface Refresh {
        void sample(PlayerId id);

        default void sampleAll(Collection<PlayerId> ids) {
            ids.forEach(this::sample);
        }
    }

    public static HostFeature feature(Plugin plugin, ServerId local, int capacity) {
        return HostFeature.of(ID, ctx -> new Session(plugin, local, capacity, ctx));
    }

    private static final class Session
        implements HostFeature.Session, Listener, Refresh, NativePlayerSessions {
        final Plugin plugin;
        final ServerId local;
        final HostContext ctx;
        final LocalPlayers directory;
        final BukkitModels models;

        record Bound(
            Player player,
            UUID token
        ) {}

        final Map<UUID, Bound> sessions = new HashMap<>();
        RegistrationHandle<PlayerDirectory> reg;
        RegistrationHandle<Refresh> refresh;
        RegistrationHandle<NativePlayerSessions> nativeSessions;
        boolean active;

        Session(Plugin plugin, ServerId local, int capacity, HostContext ctx) {
            this.plugin = plugin;
            this.local = local;
            this.ctx = ctx;
            directory = new LocalPlayers(ctx.events(), capacity);
            models = new BukkitModels(plugin);
        }

        public void start() {
            reg = ctx.services().register(PlayerDirectory.class, directory);
            refresh = ctx.services().register(Refresh.class, this);
            nativeSessions = ctx.services().register(NativePlayerSessions.class, this);
            active = true;
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            for (var p : plugin.getServer().getOnlinePlayers()) {
                join(p);
            }
        }

        private PlayerSnapshot snapshot(Player p, UUID token) {
            return new PlayerSnapshot(
                models.player(p),
                token,
                p.getName(),
                Optional.of(local),
                Optional.of(models.location(p.getLocation())),
                Locale.forLanguageTag(p.getLocale().replace('_', '-')),
                Instant.now()
            );
        }

        private void join(Player p) {
            if (!active) {
                return;
            }
            UUID token = UUID.randomUUID();
            var prior = sessions.put(p.getUniqueId(), new Bound(p, token));
            try {
                directory.join(snapshot(p, token));
            } catch (RuntimeException ex) {
                if (prior == null) {
                    sessions.remove(p.getUniqueId());
                } else {
                    sessions.put(p.getUniqueId(), prior);
                }
                throw ex;
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void joined(PlayerJoinEvent e) {
            join(e.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void quit(PlayerQuitEvent e) {
            if (!active) {
                return;
            }
            UUID id = e.getPlayer().getUniqueId();
            var bound = sessions.get(id);
            if (bound != null && bound.player() == e.getPlayer() && sessions.remove(id, bound)) {
                directory.leave(new PlayerId(id), bound.token());
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void world(PlayerChangedWorldEvent e) {
            update(e.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void locale(PlayerLocaleChangeEvent e) {
            if (!active) {
                return;
            }
            Player p = e.getPlayer();
            var token = sessionOf(p).orElse(null);
            if (token == null) {
                return;
            }
            var prior = snapshot(p, token);
            directory.update(
                new PlayerSnapshot(
                    prior.id(),
                    prior.session(),
                    prior.name(),
                    prior.server(),
                    prior.location(),
                    Locale.forLanguageTag(e.getLocale().replace('_', '-')),
                    prior.observedAt()
                )
            );
        }

        private void update(Player p) {
            if (!active) {
                return;
            }
            var token = sessionOf(p).orElse(null);
            if (token != null) {
                directory.update(snapshot(p, token));
            }
        }

        @Override
        public void sample(PlayerId id) {
            if (!plugin.getServer().isPrimaryThread()) {
                throw new IllegalStateException("Bukkit snapshot requires primary thread");
            }
            var p = plugin.getServer().getPlayer(id.value());
            if (p != null) {
                update(p);
            }
        }

        @Override
        public void sampleAll(Collection<PlayerId> ids) {
            if (!plugin.getServer().isPrimaryThread()) {
                throw new IllegalStateException("Bukkit snapshot requires primary thread");
            }
            if (!active) {
                return;
            }
            var samples = new ArrayList<PlayerSnapshot>();
            for (var id : new LinkedHashSet<>(ids)) {
                var p = plugin.getServer().getPlayer(id.value());
                var token = sessionOf(p).orElse(null);
                if (p != null && token != null) {
                    samples.add(snapshot(p, token));
                }
            }
            directory.updateBatch(samples);
        }

        @Override
        public Optional<UUID> sessionOf(Object handle) {
            if (!plugin.getServer().isPrimaryThread() || !active || !(handle instanceof Player p)) {
                return Optional.empty();
            }
            var bound = sessions.get(p.getUniqueId());
            return bound != null && bound.player() == p
                ? Optional.of(bound.token())
                : Optional.empty();
        }

        public void quiesce() {
            active = false;
            HandlerList.unregisterAll(this);
            directory.close();
            sessions.clear();
        }

        public void close() {
            quiesce();
            if (nativeSessions != null) {
                nativeSessions.close();
            }
            if (refresh != null) {
                refresh.close();
            }
            if (reg != null) {
                reg.close();
            }
        }
    }
}
