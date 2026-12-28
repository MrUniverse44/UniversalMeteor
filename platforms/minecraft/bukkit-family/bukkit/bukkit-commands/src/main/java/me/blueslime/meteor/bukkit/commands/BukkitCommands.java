package me.blueslime.meteor.bukkit.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.command.*;
import org.bukkit.plugin.java.JavaPlugin;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Classic Bukkit/Spigot bridge. Explicit plugin.yml roots are always available. Dynamic map
 * registration is an opt-in, runtime-validated adapter. No foreign root is overwritten. Paper/Folia
 * use their dedicated lifecycle registrar.
 */
public final class BukkitCommands {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-commands");

    private BukkitCommands() {}

    /** Optional syntax integration invoked ONLY for commands owned by this native mount. */
    @FunctionalInterface
    public interface NativeSyntax {
        AutoCloseable mount(Command owned, CommandRoute route, BukkitCommandSession session);
    }

    public static HostFeature feature(JavaPlugin plugin, List<String> roots) {
        var names = List.copyOf(roots);
        return HostFeature.of(ID, ctx -> new Session(plugin, names, null, false, null, ctx));
    }

    /**
     * Stable gateway for all later routes. Dynamic public aliases where the classic map supports
     * safe identity removal.
     */
    public static HostFeature gatewayFeature(
        JavaPlugin plugin,
        String gateway,
        boolean dynamic,
        NamespacedKey... dependencies
    ) {
        return gatewayFeature(plugin, gateway, dynamic, null, dependencies);
    }

    public static HostFeature gatewayFeature(
        JavaPlugin plugin,
        String gateway,
        boolean dynamic,
        NativeSyntax syntax,
        NamespacedKey... dependencies
    ) {
        return HostFeature.of(
            ID,
            ctx -> new Session(plugin, List.of(gateway), gateway, dynamic, syntax, ctx),
            dependencies
        );
    }

    private static final class Session implements HostFeature.Session, TabExecutor {
        final JavaPlugin plugin;
        final List<String> roots;
        final String gateway;
        final boolean dynamic;
        final NativeSyntax syntax;
        final HostContext ctx;
        final BukkitCommandSession commands;
        final SchedulerScope mounts;
        final Map<PluginCommand, Previous> mounted = new LinkedHashMap<>();
        final Map<CommandRoute.Token, DynamicCommand> extra = new LinkedHashMap<>();
        final Map<CommandRoute.Token, AutoCloseable> hints = new HashMap<>();
        final AtomicBoolean refreshQueued = new AtomicBoolean();
        BukkitCommandMapAccess access;
        AutoCloseable observation;
        volatile boolean active;

        record Previous(
            CommandExecutor executor,
            TabCompleter completer
        ) {}

        Session(
            JavaPlugin plugin,
            List<String> roots,
            String gateway,
            boolean dynamic,
            NativeSyntax syntax,
            HostContext ctx
        ) {
            this.plugin = plugin;
            this.roots = roots;
            this.gateway = gateway;
            this.dynamic = dynamic;
            this.syntax = syntax;
            this.ctx = ctx;
            commands = new BukkitCommandSession(
                plugin,
                ctx,
                ID,
                sender -> plugin.getServer().isPrimaryThread()
            );
            mounts = ctx.scheduler().openScope(ID.child("mounts"));
        }

        @Override
        public void start() {
            for (String root : roots) {
                PluginCommand command = Objects.requireNonNull(
                    plugin.getCommand(root),
                    "Declare command in plugin.yml: " + root
                );
                if (command.getPlugin() != plugin || mounted.containsKey(command)) {
                    throw new IllegalArgumentException("Invalid owned root " + root);
                }
                mounted.put(
                    command,
                    new Previous(command.getExecutor(), command.getTabCompleter())
                );
            }
            commands.start();
            active = true;
            mounted.keySet()
                .forEach(
                    c -> {
                        c.setExecutor(this);
                        c.setTabCompleter(this);
                    }
                );
            if (dynamic) {
                access = BukkitCommandMapAccess.discover(plugin).orElse(null);
                if (access == null) {
                    ctx.logger()
                        .warn(
                            "Dynamic command map unavailable; use /"
                                + gateway
                                + " <command>."
                        );
                } else {
                    observation = commands.commands().observeRoutes(this::requestRefresh);
                    reconcile();
                }
            }
        }

        void requestRefresh() {
            if (!active || !refreshQueued.compareAndSet(false, true)) {
                return;
            }
            try {
                mounts.execute(
                    ExecutionTarget.global(),
                    () -> {
                        refreshQueued.set(false);
                        if (active) {
                            reconcile();
                        }
                    }
                )
                    .result()
                    .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                refreshQueued.set(false);
                                if (active) {
                                    ctx.logger()
                                        .error(
                                            "Native command refresh rejected",
                                            error
                                        );
                                }
                            }
                        }
                    );
            } catch (RuntimeException failure) {
                refreshQueued.set(false);
                if (active) {
                    ctx.logger().error("Native command refresh rejected", failure);
                }
            }
        }

        void reconcile() {
            if (!plugin.getServer().isPrimaryThread()) {
                throw new IllegalStateException("Reconcile Spigot commands on primary thread");
            }
            var service = commands.commands();
            var routes = service.routes();
            boolean changed = false;
            for (var entry : new ArrayList<>(extra.entrySet())) {
                if (service.isCurrent(entry.getKey())) {
                    continue;
                }
                removeHints(entry.getKey());
                access.remove(entry.getValue());
                extra.remove(entry.getKey());
                changed = true;
            }
            String fallback = plugin.getName().toLowerCase(Locale.ROOT);
            for (var route : routes.routes()) {
                if (extra.containsKey(route.token()) || !service.isCurrent(route.token())) {
                    continue;
                }
                try {
                    var bridge = new DynamicCommand(route);
                    if (access.register(fallback, bridge, route.labels())) {
                        extra.put(route.token(), bridge);
                        changed = true;
                        if (syntax != null) {
                            try {
                                hints.put(
                                    route.token(),
                                    Objects.requireNonNull(
                                        syntax.mount(bridge, route, commands)
                                    )
                                );
                            } catch (RuntimeException failure) {
                                ctx.logger()
                                    .error(
                                        "Optional command syntax unavailable; text command retained",
                                        failure
                                    );
                            }
                        }
                    } else {
                        ctx.logger()
                            .warn(
                                "Native command labels conflict: "
                                    + route.labels()
                                    + "; gateway remains available"
                            );
                    }
                } catch (RuntimeException failure) {
                    ctx.logger().error("Unable to register native command " + route.id(), failure);
                }
            }
            if (changed) {
                try {
                    access.synchronize();
                } catch (RuntimeException failure) {
                    ctx.logger()
                        .error(
                            "Command map updated but client synchronization failed",
                            failure
                        );
                }
            }
        }

        private void removeHints(CommandRoute.Token token) {
            var hint = hints.get(token);
            if (hint != null) {
                try {
                    hint.close();
                    hints.remove(token);
                } catch (Exception failure) {
                    throw new IllegalStateException("Command hint retirement blocked", failure);
                }
            }
        }

        private boolean correctLane() {
            return active && plugin.getServer().isPrimaryThread();
        }

        private static String append(String root, String[] args) {
            return root + (args.length == 0 ? "" : " " + String.join(" ", args));
        }

        public boolean onCommand(
            CommandSender sender,
            Command command,
            String label,
            String[] args
        ) {
            if (!correctLane()) {
                return false;
            }
            var source = commands.source(sender);
            String input = Objects.equals(command.getName(), gateway)
                ? String.join(" ", args)
                : append(command.getName(), args);
            commands.reply(sender, source, commands.commands().dispatch(source, input));
            return true;
        }

        public List<String> onTabComplete(
            CommandSender sender,
            Command command,
            String alias,
            String[] args
        ) {
            if (!correctLane()) {
                return List.of();
            }
            String input = Objects.equals(command.getName(), gateway)
                ? String.join(" ", args)
                : command.getName() + " " + String.join(" ", args);
            return nativeSuggestions(
                input,
                commands.commands().suggest(commands.source(sender), input)
            );
        }

        static List<String> nativeSuggestions(String input, List<CommandSuggestion> values) {
            int offset = input.lastIndexOf(' ') + 1;
            // Bukkit exposes replacement strings only for the last space-separated token.
            // For ranges spanning tokens, do not return an incorrect replacement.
            return values.stream()
                .filter(s -> s.start() == offset && s.end() == input.length())
                .map(CommandSuggestion::replacement)
                .toList();
        }

        private final class DynamicCommand extends Command {
            final CommandRoute route;

            DynamicCommand(CommandRoute route) {
                super(route.tree().literal(), route.description(), "", route.tree().aliases());
                this.route = route;
            }

            @Override
            public boolean testPermissionSilent(CommandSender sender) {
                return correctLane()
                    && commands.commands().isCurrent(route.token())
                    && route.tree().allows(commands.source(sender));
            }

            @Override
            public boolean execute(CommandSender sender, String label, String[] args) {
                if (!correctLane()) {
                    return false;
                }
                var source = commands.source(sender);
                commands.reply(
                    sender,
                    source,
                    commands.commands()
                        .dispatch(
                            route.token(),
                            source,
                            append(route.id().toString(), args)
                        )
                );
                return true;
            }

            @Override
            public List<String> tabComplete(CommandSender sender, String label, String[] args) {
                if (!correctLane()) {
                    return List.of();
                }
                String input = route.id() + " " + String.join(" ", args);
                return nativeSuggestions(
                    input,
                    commands.commands().suggest(route.token(), commands.source(sender), input)
                );
            }
        }

        @Override
        public void quiesce() throws Exception {
            active = false;
            if (observation != null) {
                observation.close();
                observation = null;
            }
            mounts.close();
            if (access != null) {
                boolean changed = !extra.isEmpty();
                for (var entry : new ArrayList<>(extra.entrySet())) {
                    removeHints(entry.getKey());
                    access.remove(entry.getValue());
                    extra.remove(entry.getKey());
                }
                if (changed) {
                    try {
                        access.synchronize();
                    } catch (RuntimeException failure) {
                        ctx.logger()
                            .error(
                                "Command tree synchronization failed on retirement",
                                failure
                            );
                    }
                }
            }
            mounted.forEach(
                (c, p) -> {
                    if (c.getExecutor() == this) {
                        c.setExecutor(p.executor());
                    }
                    if (c.getTabCompleter() == this) {
                        c.setTabCompleter(p.completer());
                    }
                }
            );
            commands.quiesce();
        }

        @Override
        public void close() throws Exception {
            quiesce();
            commands.close();
            mounted.clear();
        }
    }
}
