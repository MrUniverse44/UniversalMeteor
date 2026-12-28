package me.blueslime.meteor.bukkit.commodore;

import com.mojang.brigadier.tree.LiteralCommandNode;
import me.lucko.commodore.Commodore;
import me.lucko.commodore.CommodoreProvider;
import me.blueslime.meteor.bukkit.commands.BukkitCommands;
import me.blueslime.meteor.commands.brigadier.BrigadierTree;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

/** Optional client-side syntax hints. Bukkit owns execution, permissions and text completion. */
public final class CommodoreCommands {
    private final Plugin plugin;
    private final Commodore commodore;
    private final Set<String> registered = new HashSet<>();

    private CommodoreCommands(Plugin plugin, Commodore commodore) {
        this.plugin = plugin;
        this.commodore = commodore;
    }

    public static Optional<CommodoreCommands> create(Plugin plugin) {
        Objects.requireNonNull(plugin);
        check(plugin);
        return CommodoreProvider.isSupported()
            ? Optional.of(new CommodoreCommands(plugin, CommodoreProvider.getCommodore(plugin)))
            : Optional.empty();
    }

    /**
     * Automatically compile each owned dynamically registered Bukkit command. Pass this optional
     * contribution to BukkitCommands.gatewayFeature on classic hosts. Commodore has no unregister
     * method: retire the visibility gate and let the command mount remove the exact owned command
     * object from CommandMap.
     */
    public static Optional<BukkitCommands.NativeSyntax> syntax(Plugin plugin) {
        return create(plugin)
            .map(
                adapter -> (owned, route, session) -> {
                    check(plugin);
                    if (!owned.getName().equalsIgnoreCase(route.tree().literal())) {
                        throw new IllegalArgumentException(
                            "Command/tree name mismatch"
                        );
                    }
                    var active = new AtomicBoolean(true);
                    adapter.commodore.register(
                        owned,
                        BrigadierTree.hints(route),
                        player -> active.get()
                            && session.active()
                            && session.commands()
                                .isCurrent(route.token())
                            && route.tree()
                                .allows(
                                    session.source(
                                        player
                                    )
                                )
                    );
                    return () -> active.set(false);
                }
            );
    }

    /** Manual display-only compatibility for an explicit, owned plugin.yml root. */
    public void register(
        PluginCommand command,
        LiteralCommandNode<?> node,
        Predicate<? super Player> visibility
    ) {
        check(plugin);
        Objects.requireNonNull(command);
        Objects.requireNonNull(node);
        Objects.requireNonNull(visibility);
        if (command.getPlugin() != plugin
            || !command.getName().equalsIgnoreCase(node.getLiteral())) {
            throw new IllegalArgumentException("Command ownership or literal mismatch");
        }
        if (!registered.add(command.getName())) {
            throw new IllegalStateException("Command syntax already registered");
        }
        try {
            commodore.register(command, node, visibility);
        } catch (RuntimeException ex) {
            registered.remove(command.getName());
            throw ex;
        }
    }

    private static void check(Plugin plugin) {
        if (!plugin.getServer().isPrimaryThread()) {
            throw new IllegalStateException("Register syntax on classic main thread");
        }
    }
}
