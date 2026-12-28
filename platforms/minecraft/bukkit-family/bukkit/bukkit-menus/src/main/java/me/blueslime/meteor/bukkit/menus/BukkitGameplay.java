package me.blueslime.meteor.bukkit.menus;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.actions.runtime.ActionRuntime;
import me.blueslime.meteor.bukkit.actions.BukkitActions;
import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.bukkit.interactions.BukkitInteractions;
import me.blueslime.meteor.bukkit.inventories.PlayerInventories;
import me.blueslime.meteor.bukkit.items.BukkitItems;
import me.blueslime.meteor.bukkit.players.BukkitPlayers;
import me.blueslime.meteor.bukkit.scheduler.BukkitSchedulers;
import me.blueslime.meteor.bukkit.ui.TickAnimations;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.expressions.api.Expression.Value;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.transfer.api.TransferService;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.time.Duration;
import java.util.*;
import java.util.function.*;

/** Optional classic host composition for the independent gameplay capabilities. */
public final class BukkitGameplay {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-gameplay");

    private BukkitGameplay() {}

    public record Settings(
        int maxActions,
        Duration actionLimit,
        Set<String> permissions,
        Function<Player, Map<String, Value>> variables,
        Predicate<String> consoleCommands,
        Predicate<String> playerCommands
    ) {
        public Settings {
            if (maxActions < 1) {
                throw new IllegalArgumentException("Action limit");
            }
            Objects.requireNonNull(actionLimit);
            permissions = Set.copyOf(permissions);
            if (permissions.size() > 110) {
                throw new IllegalArgumentException("Permission snapshot limit");
            }
            Objects.requireNonNull(variables);
            Objects.requireNonNull(consoleCommands);
            Objects.requireNonNull(playerCommands);
        }

        public static Settings safeDefaults() {
            return new Settings(
                64,
                Duration.ofMinutes(2),
                Set.of(),
                p -> Map.of(),
                c -> false,
                c -> false
            );
        }
    }

    /**
     * A caller can compose optional additional factory definitions (e.g. PacketEvents) before
     * compiling plans.
     */
    public record Services(
        BukkitExecution execution,
        ActionRuntime actions,
        BukkitItems items,
        PlayerInventories inventories,
        BukkitMenus menus,
        BukkitInteractions interactions,
        TickAnimations animations,
        BukkitActions factories,
        Function<Player, ActionContext> capture
    ) {
        public ActionCompiler compiler(Collection<ActionCompiler.Definition> extra) {
            var all = new ArrayList<>(factories.definitions());
            all.addAll(extra);
            return new ActionCompiler(all);
        }
    }

    public static HostFeature feature(
        Plugin plugin,
        Settings settings,
        NamespacedKey... extraDependencies
    ) {
        BukkitSchedulers.requireClassic(plugin);
        var deps = new LinkedHashSet<NamespacedKey>(List.of(extraDependencies));
        deps.add(BukkitPlayers.ID);
        return HostFeature.of(
            ID,
            ctx -> new Session(plugin, settings, ctx),
            deps.toArray(NamespacedKey[]::new)
        );
    }

    private static final class Session implements HostFeature.Session {
        private final Plugin plugin;
        private final Settings settings;
        private final HostContext context;
        private Services services;
        private final List<RegistrationHandle<?>> handles = new ArrayList<>();

        Session(Plugin plugin, Settings settings, HostContext context) {
            this.plugin = plugin;
            this.settings = settings;
            this.context = context;
        }

        @Override
        public void start() {
            var directory = context.services().require(PlayerDirectory.class);
            var execution = BukkitExecution.classic(
                plugin,
                context.scheduler(),
                ID.child("native"),
                directory
            );
            ActionRuntime runtime;
            try {
                runtime = new ActionRuntime(
                    context.io(),
                    ID.child("actions"),
                    ExpressionRuntime.standard(),
                    settings.maxActions(),
                    settings.actionLimit()
                );
            } catch (RuntimeException e) {
                execution.close();
                throw e;
            }
            try {
                Function<Player, ActionContext> capture = p -> {
                    execution.requirePlayerLane(p.getUniqueId());
                    return execution.capture(
                        p,
                        settings.variables().apply(p),
                        settings.permissions()
                    );
                };
                var items = new BukkitItems(plugin);
                var inventories = new PlayerInventories(items, execution);
                var menus = new BukkitMenus(
                    execution,
                    items,
                    runtime,
                    capture,
                    result -> plugin.getLogger().fine("Menu action " + result)
                );
                var interactions = new BukkitInteractions(
                    items,
                    runtime,
                    capture,
                    (BukkitInteractions.Ownership) inventories::ownsAt,
                    result -> plugin.getLogger().fine("Interaction action " + result)
                );
                var animations = new TickAnimations(execution);
                var factories = new BukkitActions(
                    execution,
                    context.services().find(TransferService.class),
                    Optional.of(menus),
                    settings.consoleCommands(),
                    settings.playerCommands()
                );
                services = new Services(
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
                for (var player : plugin.getServer().getOnlinePlayers()) {
                    inventories.clear(player);
                }
                var manager = plugin.getServer().getPluginManager();
                manager.registerEvents(inventories, plugin);
                manager.registerEvents(menus, plugin);
                manager.registerEvents(interactions, plugin);
                handles.add(context.services().register(Services.class, services));
                handles.add(context.services().register(BukkitExecution.class, execution));
                handles.add(context.services().register(ActionEngine.class, runtime));
            } catch (RuntimeException ex) {
                if (services == null) {
                    runtime.close();
                    execution.close();
                }
                throw ex;
            }
        }

        @Override
        public void quiesce() {
            if (services == null) {
                return;
            }
            services.interactions().close();
            services.actions().shutdown();
            services.animations().close();
            services.execution().close();
            services.actions().close();
            // Classic control thread owns all player lanes. Do not dispatch and block on ourselves.
            for (var p : plugin.getServer().getOnlinePlayers()) {
                services.menus().closeForShutdown(p);
                services.inventories().clear(p);
            }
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
