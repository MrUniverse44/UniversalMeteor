package me.blueslime.meteor.folia.adapter;

import me.blueslime.meteor.folia.scheduler.FoliaNativePort;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.players.runtime.LocalPlayers;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.player.*;
import org.bukkit.event.world.*;
import org.bukkit.plugin.Plugin;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;

/** Region-owned player snapshots and explicit scheduler bindings. */
public final class FoliaPresence {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:folia-presence");

    public interface Refresh {
        CompletionStage<Boolean> sample(PlayerId id);
    }

    public static HostFeature feature(
        Plugin plugin,
        FoliaNativePort port,
        ServerId local,
        int capacity
    ) {
        return HostFeature.of(ID, ctx -> new Session(plugin, port, local, capacity, ctx));
    }

    private static final class Session
        implements HostFeature.Session, Listener, Refresh, NativePlayerSessions {
        final Plugin plugin;
        final FoliaNativePort port;
        final ServerId local;
        final LocalPlayers directory;
        final HostContext ctx;
        final me.blueslime.meteor.minecraft.status.runtime.PingGate gate = new me.blueslime.meteor.minecraft.status.runtime.PingGate();
        final java.util.List<io.papermc.paper.threadedregions.scheduler.ScheduledTask> seeds = new java.util.ArrayList<>();

        record Bound(
            Player player,
            UUID token
        ) {}

        final Map<UUID, Bound> sessions = new ConcurrentHashMap<>();
        RegistrationHandle<PlayerDirectory> registration;
        RegistrationHandle<FoliaNativePort> binding;
        RegistrationHandle<Refresh> refresh;
        RegistrationHandle<NativePlayerSessions> nativeSessions;
        SchedulerScope sampling;
        volatile boolean active;

        Session(Plugin p, FoliaNativePort port, ServerId local, int capacity, HostContext ctx) {
            this.plugin = p;
            this.port = port;
            this.local = local;
            this.ctx = ctx;
            directory = new LocalPlayers(ctx.events(), capacity);
        }

        public void start() {
            registration = ctx.services().register(PlayerDirectory.class, directory);
            binding = ctx.services().register(FoliaNativePort.class, port);
            sampling = ctx.scheduler().openScope(ID.child("sampling"));
            refresh = ctx.services().register(Refresh.class, this);
            nativeSessions = ctx.services().register(NativePlayerSessions.class, this);
            active = true;
            for (World w : plugin.getServer().getWorlds()) {
                port.bind(w);
            }
            plugin.getServer().getPluginManager().registerEvents(this, plugin);
            for (Player p : plugin.getServer().getOnlinePlayers()) {
                var seed = p.getScheduler()
                    .run(
                        plugin,
                        t -> gate.run(
                            () -> {
                                if (active && p.isOnline()) {
                                    join(p);
                                }
                            }
                        ),
                        () -> {}
                    );
                if (seed != null) {
                    seeds.add(seed);
                }
            }
        }

        public void quiesce() throws Exception {
            active = false;
            if (sampling != null) {
                sampling.shutdown();
            }
            gate.seal();
            HandlerList.unregisterAll(this);
            seeds.forEach(io.papermc.paper.threadedregions.scheduler.ScheduledTask::cancel);
            seeds.clear();
            if (!gate.drain(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Folia presence callbacks outstanding");
            }
            if (sampling != null && !sampling.awaitIdle(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Folia presence samples outstanding");
            }
            directory.close();
            sessions.clear();
            port.clear();
        }

        public void close() throws Exception {
            quiesce();
            if (sampling != null) {
                sampling.close();
            }
            if (nativeSessions != null) {
                nativeSessions.close();
            }
            if (refresh != null) {
                refresh.close();
            }
            if (registration != null) {
                registration.close();
            }
            if (binding != null) {
                binding.close();
            }
        }

        PlayerSnapshot snapshot(Player p, UUID token) {
            if (!plugin.getServer().isOwnedByCurrentRegion(p)) {
                throw new IllegalStateException("Player affinity");
            }
            var l = p.getLocation();
            var w = new WorldId(NamespacedKey.parse(l.getWorld().getKey().toString()));
            return new PlayerSnapshot(
                new PlayerId(p.getUniqueId()),
                token,
                p.getName(),
                Optional.of(local),
                Optional.of(
                    new MinecraftLocation(
                        w,
                        l.getX(),
                        l.getY(),
                        l.getZ(),
                        l.getYaw(),
                        l.getPitch()
                    )
                ),
                p.locale(),
                Instant.now()
            );
        }

        void join(Player p) {
            if (!active) {
                return;
            }
            port.bind(p);
            var token = UUID.randomUUID();
            var replacement = new Bound(p, token);
            var prior = sessions.put(p.getUniqueId(), replacement);
            try {
                directory.join(snapshot(p, token));
            } catch (RuntimeException failure) {
                if (prior == null) {
                    sessions.remove(p.getUniqueId(), replacement);
                } else {
                    sessions.replace(p.getUniqueId(), replacement, prior);
                }
                throw failure;
            }
        }

        @Override
        public Optional<UUID> sessionOf(Object handle) {
            if (!active
                || !(handle instanceof Player p)
                || !plugin.getServer().isOwnedByCurrentRegion(p)) {
                return Optional.empty();
            }
            var bound = sessions.get(p.getUniqueId());
            return bound != null && bound.player() == p
                ? Optional.of(bound.token())
                : Optional.empty();
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void join(PlayerJoinEvent e) {
            gate.run(() -> join(e.getPlayer()));
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void leave(PlayerQuitEvent e) {
            gate.run(
                () -> {
                    if (!active) {
                        return;
                    }
                    var p = e.getPlayer();
                    var bound = sessions.get(p.getUniqueId());
                    if (bound != null
                        && bound.player() == p
                        && sessions.remove(p.getUniqueId(), bound)) {
                        directory.leave(new PlayerId(p.getUniqueId()), bound.token());
                    }
                    port.unbind(p);
                }
            );
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void world(PlayerChangedWorldEvent e) {
            gate.run(
                () -> {
                    if (!active) {
                        return;
                    }
                    var p = e.getPlayer();
                    var bound = sessions.get(p.getUniqueId());
                    if (bound != null && bound.player() == p) {
                        directory.update(snapshot(p, bound.token()));
                    }
                }
            );
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void locale(PlayerLocaleChangeEvent e) {
            gate.run(
                () -> {
                    if (!active) {
                        return;
                    }
                    var p = e.getPlayer();
                    var bound = sessions.get(p.getUniqueId());
                    if (bound != null && bound.player() == p) {
                        var prior = snapshot(p, bound.token());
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
                }
            );
        }

        @Override
        public CompletionStage<Boolean> sample(PlayerId id) {
            var bound = sessions.get(id.value());
            if (!active || bound == null) {
                return CompletableFuture.completedStage(false);
            }
            // A reconnect between submission and execution must not sample the new player as the
            // old session.
            try {
                return sampling.submit(
                    ExecutionTarget.entity(id.value()),
                    cancel -> {
                        cancel.checkpoint();
                        if (!active || sessions.get(id.value()) != bound) {
                            return false;
                        }
                        return directory.update(
                            snapshot(bound.player(), bound.token())
                        );
                    }
                )
                    .result();
            } catch (RuntimeException e) {
                return CompletableFuture.failedStage(e);
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void loaded(WorldLoadEvent e) {
            gate.run(
                () -> {
                    if (active) {
                        port.bind(e.getWorld());
                    }
                }
            );
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void unloaded(WorldUnloadEvent e) {
            gate.run(() -> port.unbind(e.getWorld()));
        }
    }
}
