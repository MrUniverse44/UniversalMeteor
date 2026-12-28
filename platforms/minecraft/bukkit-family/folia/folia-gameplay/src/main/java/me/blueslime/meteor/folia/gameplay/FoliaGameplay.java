package me.blueslime.meteor.folia.gameplay;

import me.blueslime.meteor.actions.api.ActionEngine;
import me.blueslime.meteor.actions.runtime.ActionRuntime;
import me.blueslime.meteor.bukkit.actions.BukkitActions;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.bukkit.interactions.BukkitInteractions;
import me.blueslime.meteor.bukkit.inventories.PlayerInventories;
import me.blueslime.meteor.bukkit.items.BukkitItems;
import me.blueslime.meteor.bukkit.menus.*;
import me.blueslime.meteor.bukkit.ui.TickAnimations;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.folia.scheduler.FoliaNativePort;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.transfer.api.TransferService;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.*;
import java.util.concurrent.*;

/**
 * Region-affine optional gameplay composition. The host may use the same Services contract as
 * classic Bukkit without using classic schedulers or global inventory loops. Requires an explicit
 * async preparation before unloading while managed views exist.
 */
public final class FoliaGameplay {
    public static final NamespacedKey ID = BukkitGameplay.ID;
    public static final NamespacedKey DEFAULT_PRESENCE = NamespacedKey.parse("meteor:folia-presence");

    private FoliaGameplay() {}

    public interface Preparation {
        CompletionStage<Void> prepareStop();

        boolean prepared();
    }

    public static HostFeature feature(
        Plugin plugin,
        BukkitGameplay.Settings settings,
        NamespacedKey presence,
        NamespacedKey... extraDependencies
    ) {
        Objects.requireNonNull(plugin);
        Objects.requireNonNull(settings);
        var deps = new LinkedHashSet<NamespacedKey>(List.of(extraDependencies));
        deps.add(Objects.requireNonNull(presence));
        return HostFeature.of(
            ID,
            ctx -> new Session(plugin, settings, ctx),
            deps.toArray(NamespacedKey[]::new)
        );
    }

    public static HostFeature feature(Plugin plugin, BukkitGameplay.Settings settings) {
        return feature(plugin, settings, DEFAULT_PRESENCE);
    }

    private static final class Session implements HostFeature.Session, Preparation {
        private final Plugin plugin;
        private final BukkitGameplay.Settings settings;
        private final HostContext context;
        private final List<RegistrationHandle<?>> handles = new ArrayList<>();
        private final List<io.papermc.paper.threadedregions.scheduler.ScheduledTask> seeds = new ArrayList<>();
        private final me.blueslime.meteor.bukkit.ui.GameplayAdmission seedAdmission = new me.blueslime.meteor.bukkit.ui.GameplayAdmission();
        private BukkitGameplay.Services services;
        private FoliaNativePort port;
        private SchedulerScope cleanup;
        private volatile CompletableFuture<Void> preparation;

        Session(Plugin plugin, BukkitGameplay.Settings settings, HostContext context) {
            this.plugin = plugin;
            this.settings = settings;
            this.context = context;
        }

        @Override
        public void start() {
            var directory = context.services().require(PlayerDirectory.class);
            port = context.services().require(FoliaNativePort.class);
            var execution = new BukkitExecution(
                context.scheduler(),
                ID.child("region-native"),
                directory,
                id -> port.ownedEntity(id)
                    .filter(Player.class::isInstance)
                    .map(Player.class::cast),
                p -> plugin.getServer().isOwnedByCurrentRegion(p)
            );
            ActionRuntime runtime = null;
            try {
                runtime = new ActionRuntime(
                    context.io(),
                    ID.child("region-actions"),
                    ExpressionRuntime.standard(),
                    settings.maxActions(),
                    settings.actionLimit()
                );
                cleanup = context.scheduler().openScope(ID.child("region-cleanup"));
                java.util.function.Function<Player, me.blueslime.meteor.actions.api.ActionContext> capture = p -> {
                    execution.requirePlayerLane(p);
                    return execution.capture(
                        p,
                        settings.variables().apply(p),
                        settings.permissions()
                    );
                };
                var items = new BukkitItems(plugin);
                var inventories = new PlayerInventories(items, execution);
                var menus = new BukkitMenus(execution, items, runtime, capture);
                var interactions = new BukkitInteractions(
                    items,
                    runtime,
                    capture,
                    (BukkitInteractions.Ownership) inventories::ownsAt
                );
                var animations = new TickAnimations(execution);
                var factories = new BukkitActions(
                    execution,
                    context.services().find(TransferService.class),
                    Optional.of(menus),
                    settings.consoleCommands(),
                    settings.playerCommands()
                );
                services = new BukkitGameplay.Services(
                    execution,
                    runtime,
                    items,
                    inventories,
                    menus,
                    interactions,
                    animations,
                    factories,
                    capture
                );
                var manager = plugin.getServer().getPluginManager();
                manager.registerEvents(inventories, plugin);
                manager.registerEvents(menus, plugin);
                manager.registerEvents(interactions, plugin);
                // Already-online players during an enabled reload: scrub on the player's own lane.
                for (var p : plugin.getServer().getOnlinePlayers()) {
                    var task = p.getScheduler()
                        .run(
                            plugin,
                            callback -> {
                                try (var lease = seedAdmission.enter()) {
                                    if (plugin.getServer()
                                        .isOwnedByCurrentRegion(p)) {
                                        inventories.clear(p);
                                    }
                                } catch (RejectedExecutionException sealed) {
                                    /* stopping */
                                }
                            },
                            () -> {}
                        );
                    if (task != null) {
                        seeds.add(task);
                    }
                }
                handles.add(context.services().register(BukkitGameplay.Services.class, services));
                handles.add(context.services().register(BukkitExecution.class, execution));
                handles.add(context.services().register(ActionEngine.class, runtime));
                handles.add(context.services().register(Preparation.class, this));
            } catch (RuntimeException failure) {
                if (services == null) {
                    if (cleanup != null) {
                        cleanup.close();
                    }
                    if (runtime != null) {
                        runtime.close();
                    }
                    execution.close();
                }
                throw failure;
            }
        }

        @Override
        public synchronized CompletionStage<Void> prepareStop() {
            if (services == null) {
                return CompletableFuture.completedStage(null);
            }
            if (preparation != null && !preparation.isCompletedExceptionally()) {
                return preparation.minimalCompletionStage();
            }
            var result = new CompletableFuture<Void>();
            preparation = result;
            var s = services;
            seeds.forEach(io.papermc.paper.threadedregions.scheduler.ScheduledTask::cancel);
            seeds.clear();
            try {
                s.interactions().close();
                s.actions().shutdown();
                s.animations().close();
                CompletableFuture.allOf(
                    s.inventories().seal().toCompletableFuture(),
                    s.menus().seal().toCompletableFuture(),
                    seedAdmission.seal().toCompletableFuture()
                )
                    .thenCompose(v -> cleanPlayers(s))
                    .whenComplete(
                        (v, error) -> {
                            if (error != null) {
                                result.completeExceptionally(error);
                            } else {
                                result.complete(null);
                            }
                        }
                    );
            } catch (RuntimeException e) {
                result.completeExceptionally(e);
            }
            return result.minimalCompletionStage();
        }

        private boolean active(BukkitGameplay.Services s, UUID id) {
            return s.inventories().activePlayers().contains(id)
                || s.menus().activePlayers().contains(id);
        }

        private CompletionStage<Void> cleanPlayers(BukkitGameplay.Services s) {
            var ids = new LinkedHashSet<>(s.inventories().activePlayers());
            ids.addAll(s.menus().activePlayers());
            var work = new ArrayList<CompletableFuture<Void>>();
            for (var id : ids) {
                if (!active(s, id)) {
                    continue;
                }
                CompletionStage<Void> scheduled;
                try {
                    scheduled = cleanup.<Void>submit(
                        ExecutionTarget.entity(id),
                        token -> {
                            token.checkpoint();
                            var player = port.ownedEntity(id)
                                .filter(Player.class::isInstance)
                                .map(Player.class::cast);
                            if (player.isPresent()) {
                                s.menus()
                                    .closeForShutdown(player.orElseThrow());
                                s.inventories().clear(player.orElseThrow());
                            } else if (active(s, id)) {
                                throw new CancellationException(
                                    "Active gameplay player not available on owning lane: "
                                        + id
                                );
                            }
                            return null;
                        }
                    )
                        .result();
                } catch (RuntimeException e) {
                    scheduled = CompletableFuture.failedStage(e);
                }
                work.add(
                    scheduled
                        .handle(
                            (v, error) -> {
                                if (error != null && active(s, id)) {
                                    throw new CompletionException(error);
                                }
                                return (Void) null;
                            }
                        )
                        .toCompletableFuture()
                );
            }
            return CompletableFuture.allOf(work.toArray(CompletableFuture[]::new))
                .thenRun(
                    () -> {
                        if (!s.inventories().activePlayers().isEmpty()
                            || !s.menus().activePlayers().isEmpty()) {
                            throw new IllegalStateException(
                                "Region gameplay sessions remain"
                            );
                        }
                    }
                );
        }

        @Override
        public boolean prepared() {
            var p = preparation;
            return p != null && p.isDone() && !p.isCompletedExceptionally() && !p.isCancelled();
        }

        @Override
        public void quiesce() {
            if (services == null) {
                return;
            }
            if (!prepared()) {
                prepareStop();
                if (!prepared()) {
                    throw new IllegalStateException(
                        "Folia gameplay must complete Preparation.prepareStop() asynchronously while enabled before native shutdown"
                    );
                }
            }
            cleanup.close();
            services.execution().close();
            services.actions().close();
            services.menus().close();
            services.inventories().close();
        }

        @Override
        public void close() {
            handles.reversed().forEach(RegistrationHandle::close);
            handles.clear();
            services = null;
        }
    }
}
