package me.blueslime.meteor.bungeecord.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.proxy.common.ProxyCallbackGate;
import me.blueslime.meteor.text.legacy.LegacyText;
import me.blueslime.meteor.text.bungeecord.BungeeText;
import net.md_5.bungee.api.CommandSender;
import net.md_5.bungee.api.connection.ProxiedPlayer;
import net.md_5.bungee.api.plugin.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BungeeCommands {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bungee-commands");

    private BungeeCommands() {}

    public static HostFeature feature(Plugin plugin, List<String> labels) {
        return HostFeature.of(ID, ctx -> new Session(plugin, List.copyOf(labels), null, ctx));
    }

    public static HostFeature gatewayFeature(
        Plugin plugin,
        String gateway,
        NamespacedKey... dependencies
    ) {
        var label = CommandNode.normalizeLabel(gateway);
        return HostFeature.of(ID, ctx -> new Session(plugin, List.of(), label, ctx), dependencies);
    }

    private static final class Session implements HostFeature.Session {
        final Plugin plugin;
        final List<String> labels;
        final String gateway;
        final HostContext ctx;
        final CommandRuntime runtime;
        final ProxyCallbackGate gate = new ProxyCallbackGate();
        final List<Command> fixed = new ArrayList<>();
        final SchedulerScope reconciles;
        final AtomicBoolean refreshQueued = new AtomicBoolean();
        final NativeRouteMounts<Command> mounts;
        me.blueslime.meteor.container.api.RegistrationHandle<CommandService> registration;
        volatile PlayerDirectory players;
        volatile NativePlayerSessions nativeSessions;
        volatile boolean active;
        AutoCloseable observation;

        Session(Plugin plugin, List<String> labels, String gateway, HostContext ctx) {
            this.plugin = plugin;
            this.labels = labels;
            this.gateway = gateway;
            this.ctx = ctx;
            runtime = new CommandRuntime(
                ctx.scheduler(),
                CommandLimits.defaults(),
                e -> ctx.logger().error("Bungee command failed", e)
            );
            reconciles = ctx.scheduler().openScope(ID.child("reconcile"));
            mounts = new NativeRouteMounts<>(
                runtime,
                new NativeRouteMounts.Port<>() {
                    public Optional<Command> mount(CommandRoute route) {
                        return mountRoute(route);
                    }

                    public void unmount(Command command) {
                        plugin.getProxy().getPluginManager().unregisterCommand(command);
                    }
                },
                e -> ctx.logger()
                    .error(
                        "Bungee native command reconciliation failed",
                        e
                    )
            );
        }

        final class Source implements CommandSource {
            final CommandSender sender;
            final PlayerId player;
            final UUID session;

            Source(CommandSender sender) {
                this.sender = sender;
                player = sender instanceof ProxiedPlayer p ? new PlayerId(p.getUniqueId()) : null;
                var directory = players;
                var nativeLookup = nativeSessions;
                session = player == null
                    ? null
                    : nativeLookup != null
                        ? nativeLookup.sessionOf(sender).orElse(null)
                        : directory == null
                            ? null
                            : directory
                                .find(player)
                                .map(p -> p.session())
                                .orElse(null);
            }

            public boolean isCurrent() {
                if (!active) {
                    return false;
                }
                if (player == null) {
                    return true;
                }
                var p = (ProxiedPlayer) sender;
                var directory = players;
                var nativeLookup = nativeSessions;
                return p.isConnected()
                    && plugin.getProxy().getPlayer(player.value()) == p
                    && (nativeLookup == null
                        || session != null
                            && nativeLookup
                                .sessionOf(sender)
                                .filter(session::equals)
                                .isPresent())
                    && (directory == null
                        || session != null
                            && directory
                                .find(player)
                                .filter(s -> s.session().equals(session))
                                .isPresent());
            }

            public String identity() {
                return player == null ? sender.getName() : player.value().toString();
            }

            public Kind kind() {
                return player != null
                    ? Kind.PLAYER
                    : sender == plugin.getProxy().getConsole() ? Kind.CONSOLE : Kind.OTHER;
            }

            public boolean hasPermission(String permission) {
                try {
                    return isCurrent() && sender.hasPermission(permission);
                } catch (RuntimeException e) {
                    return false;
                }
            }

            public Optional<ExecutionTarget> affinity() {
                return Optional.of(ExecutionTarget.async());
            }
        }

        public void start() {
            players = ctx.services().find(PlayerDirectory.class).orElse(null);
            nativeSessions = ctx.services().find(NativePlayerSessions.class).orElse(null);
            registration = ctx.services().register(CommandService.class, runtime);
            active = true;
            var roots = gateway == null ? labels : List.of(gateway);
            for (var label : roots) {
                var name = CommandNode.normalizeLabel(label);
                if (!free(Set.of(name))) {
                    throw new IllegalArgumentException("Command root conflict: " + name);
                }
                var bridge = new Bridge(name, null, List.of());
                plugin.getProxy().getPluginManager().registerCommand(plugin, bridge);
                fixed.add(bridge);
            }
            if (gateway != null) {
                observation = runtime.observeRoutes(this::requestRefresh);
                mounts.reconcile();
            }
        }

        boolean free(Collection<String> names) {
            var taken = new HashSet<String>();
            plugin.getProxy()
                .getPluginManager()
                .getCommands()
                .forEach(e -> taken.add(e.getKey().toLowerCase(Locale.ROOT)));
            return names.stream().noneMatch(taken::contains);
        }

        Optional<Command> mountRoute(CommandRoute route) {
            var names = new LinkedHashSet<>(route.labels());
            if (route.id().toString().matches("[a-z0-9_.-]+:[a-z0-9_.-]+")) {
                names.add(route.id().toString());
            }
            if (!free(names)) {
                ctx.logger()
                    .warn(
                        "Bungee native command label conflict: "
                            + names
                            + "; use /"
                            + gateway
                    );
                return Optional.empty();
            }
            names.remove(route.tree().literal());
            var bridge = new Bridge(route.tree().literal(), route, List.copyOf(names));
            var manager = plugin.getProxy().getPluginManager();
            try {
                manager.registerCommand(plugin, bridge);
                return Optional.of(bridge);
            } catch (RuntimeException failure) {
                manager.unregisterCommand(bridge);
                throw failure;
            }
        }

        final class Bridge extends Command implements TabExecutor {
            final CommandRoute route;

            Bridge(String label, CommandRoute route, List<String> aliases) {
                super(label, null, aliases.toArray(String[]::new));
                this.route = route;
            }

            @Override
            public boolean hasPermission(CommandSender sender) {
                var source = new Source(sender);
                return source.isCurrent()
                    && (route == null
                        || runtime.isCurrent(route.token()) && route.tree().allows(source));
            }

            private String input(String[] arguments, boolean completion) {
                if (route == null && getName().equals(gateway)) {
                    return String.join(" ", arguments);
                }
                String root = route == null ? getName() : route.id().toString();
                return root
                    + (arguments.length == 0 && !completion
                        ? ""
                        : " " + String.join(" ", arguments));
            }

            @Override
            public void execute(CommandSender sender, String[] args) {
                gate.dispatch(
                    () -> {
                        var source = new Source(sender);
                        String input = input(args, false);
                        var call = route == null
                            ? runtime.dispatch(source, input)
                            : runtime.dispatch(route.token(), source, input);
                        call.whenComplete(
                            (r, e) -> gate.dispatch(
                                () -> {
                                    if (!source.isCurrent()) {
                                        return;
                                    }
                                    if (e != null) {
                                        sender.sendMessage("Command failed");
                                        return;
                                    }
                                    var renderer = new BungeeText();
                                    r.messages()
                                        .forEach(
                                            message -> sender.sendMessage(
                                                renderer
                                                    .render(
                                                        LegacyText
                                                            .parse(
                                                                message
                                                            )
                                                    )
                                            )
                                        );
                                    if (!r.usage().isEmpty()) {
                                        sender.sendMessage(
                                            "Usage: " + r.usage()
                                        );
                                    }
                                }
                            )
                        );
                    }
                );
            }

            @Override
            public Iterable<String> onTabComplete(CommandSender sender, String[] args) {
                var result = new java.util.concurrent.atomic.AtomicReference<List<String>>(List.of());
                gate.dispatch(
                    () -> {
                        String input = input(args, true);
                        int start = input.lastIndexOf(' ') + 1;
                        var source = new Source(sender);
                        var suggestions = route == null
                            ? runtime.suggest(source, input)
                            : runtime.suggest(route.token(), source, input);
                        result.set(
                            suggestions.stream()
                                .filter(
                                    s -> s.start() == start
                                        && s.end() == input.length()
                                )
                                .map(CommandSuggestion::replacement)
                                .toList()
                        );
                    }
                );
                return result.get();
            }
        }

        void requestRefresh() {
            if (!active || !refreshQueued.compareAndSet(false, true)) {
                return;
            }
            try {
                reconciles
                    .execute(
                        ExecutionTarget.async(),
                        () -> {
                            refreshQueued.set(false);
                            if (active) {
                                mounts.reconcile();
                            }
                        }
                    )
                    .result()
                    .whenComplete(
                        (result, error) -> {
                            if (error != null) {
                                refreshQueued.set(false);
                                if (active) {
                                    ctx.logger().error("Bungee refresh rejected", error);
                                }
                            }
                        }
                    );
            } catch (RuntimeException e) {
                refreshQueued.set(false);
                if (active) {
                    ctx.logger().error("Bungee refresh rejected", e);
                }
            }
        }

        public void quiesce() throws Exception {
            active = false;
            gate.seal();
            if (observation != null) {
                observation.close();
                observation = null;
            }
            reconciles.close();
            mounts.close();
            var manager = plugin.getProxy().getPluginManager();
            fixed.forEach(manager::unregisterCommand);
            fixed.clear();
            if (!gate.awaitIdle(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Bungee callbacks outstanding");
            }
            runtime.close();
        }

        public void close() throws Exception {
            quiesce();
            if (registration != null) {
                registration.close();
            }
            players = null;
            nativeSessions = null;
        }
    }
}
