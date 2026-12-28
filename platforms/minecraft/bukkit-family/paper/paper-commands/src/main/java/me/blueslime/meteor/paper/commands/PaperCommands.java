package me.blueslime.meteor.paper.commands;

import com.mojang.brigadier.tree.CommandNode;
import io.papermc.paper.command.brigadier.CommandSourceStack;
import io.papermc.paper.command.brigadier.Commands;
import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import me.blueslime.meteor.bukkit.commands.BukkitCommandSession;
import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.brigadier.BrigadierTree;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.PlatformType;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.*;
import java.util.concurrent.CompletionStage;

/**
 * Paper 1.21 lifecycle-native Brigadier registration. Also uses the real player owner lane on
 * Folia. The public registrar is lifecycle-bound: late registrations remain callable via a stable
 * native gateway and become typed native roots on the next COMMANDS event, without illegal
 * dispatcher mutations or forced reload.
 */
public final class PaperCommands {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:paper-commands");

    private PaperCommands() {}

    public static HostFeature feature(
        JavaPlugin plugin,
        String gateway,
        NamespacedKey... dependencies
    ) {
        String root = me.blueslime.meteor.commands.api.CommandNode.normalizeLabel(gateway);
        return HostFeature.of(ID, ctx -> new Session(plugin, root, ctx), dependencies);
    }

    private static final class Session
        implements HostFeature.Session, BrigadierTree.Bridge<CommandSourceStack> {
        final JavaPlugin plugin;
        final HostContext ctx;
        final String gateway;
        final BukkitCommandSession commands;
        final Map<String, CommandNode<CommandSourceStack>> owned = new HashMap<>();
        volatile boolean active;

        Session(JavaPlugin plugin, String gateway, HostContext ctx) {
            this.plugin = plugin;
            this.gateway = gateway;
            this.ctx = ctx;
            boolean folia = ctx.platform().descriptor().type() == PlatformType.FOLIA;
            commands = new BukkitCommandSession(
                plugin,
                ctx,
                ID,
                sender -> {
                    if (!folia) {
                        return plugin.getServer().isPrimaryThread();
                    }
                    if (sender instanceof Player player) {
                        return plugin.getServer().isOwnedByCurrentRegion(player);
                    }
                    // A command block/other arbitrary sender does not acquire a
                    // fictitious global lane.
                    return (sender instanceof ConsoleCommandSender
                        || sender instanceof RemoteConsoleCommandSender)
                        && plugin.getServer().isGlobalTickThread();
                }
            );
        }

        @Override
        public void start() {
            commands.start();
            active = true;
            plugin.getLifecycleManager()
                .registerEventHandler(
                    LifecycleEvents.COMMANDS,
                    event -> {
                        if (active) {
                            register(event.registrar());
                        }
                    }
                );
        }

        synchronized void register(Commands registrar) {
            if (!active) {
                return;
            }
            var dispatcher = registrar.getDispatcher();
            var root = dispatcher.getRoot();
            String prefix = plugin.getName().toLowerCase(Locale.ROOT) + ":";
            // The registrar can override main/namespaced roots, so preflight both.
            if (free(root, prefix, List.of(gateway))) {
                remember(
                    root,
                    registrar.register(
                        BrigadierTree.gateway(gateway, this),
                        "Meteor command gateway",
                        List.of()
                    )
                );
            } else {
                ctx.logger().warn("Paper Meteor gateway conflicts: " + gateway);
            }
            for (var route : commands.commands().routes().routes()) {
                if (!commands.commands().isCurrent(route.token())
                    || route.labels().contains(gateway)) {
                    continue;
                }
                if (!free(root, prefix, route.labels())) {
                    ctx.logger()
                        .warn(
                            "Paper command labels already owned by another plugin: "
                                + route.labels()
                        );
                    continue;
                }
                try {
                    var tree = BrigadierTree.build(route, route.tree().literal(), this);
                    remember(
                        root,
                        registrar.register(tree, route.description(), route.tree().aliases())
                    );
                } catch (RuntimeException error) {
                    ctx.logger().error("Paper command registration failed: " + route.id(), error);
                }
            }
            // No retained stale generation references. Roots not in current dispatcher can be
            // forgotten.
            owned.entrySet().removeIf(e -> root.getChild(e.getKey()) != e.getValue());
        }

        private boolean free(
            CommandNode<CommandSourceStack> root,
            String prefix,
            List<String> labels
        ) {
            for (var label : labels) {
                for (var name : List.of(label, prefix + label)) {
                    var existing = root.getChild(name);
                    if (existing != null && owned.get(name) != existing) {
                        return false;
                    }
                }
            }
            return true;
        }

        private void remember(CommandNode<CommandSourceStack> root, Set<String> actual) {
            for (var label : actual) {
                var child = root.getChild(label);
                if (child != null) {
                    owned.put(label, child);
                }
            }
        }

        @Override
        public CommandSource source(CommandSourceStack nativeSource) {
            return commands.source(nativeSource.getSender());
        }

        @Override
        public CommandService commands() {
            return commands.commands();
        }

        @Override
        public void reply(
            CommandSourceStack nativeSource,
            CommandSource source,
            CompletionStage<CommandResult> result
        ) {
            commands.reply(nativeSource.getSender(), source, result);
        }

        @Override
        public void quiesce() {
            active = false;
            commands.quiesce();
            synchronized (this) {
                owned.clear();
            }
            // Paper owns the lifecycle handler/native registrations and supplies a new tree
            // on its next COMMANDS event. Old nodes fail their generation/source guards.
        }

        @Override
        public void close() {
            quiesce();
            commands.close();
        }
    }
}
