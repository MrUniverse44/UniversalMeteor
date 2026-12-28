package me.blueslime.meteor.velocity.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.brigadier.BrigadierTree;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.proxy.common.ProxyCallbackGate;
import me.blueslime.meteor.text.adventure.AdventureText;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.text.legacy.LegacyText;
import com.velocitypowered.api.command.BrigadierCommand;
import com.velocitypowered.api.command.CommandMeta;
import com.velocitypowered.api.command.RawCommand;
import com.velocitypowered.api.proxy.*;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Real Velocity Brigadier roots, aliases and revision reconciliation. No proxy main-thread
 * assumption.
 */
public final class VelocityCommands {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-commands");

    private VelocityCommands() {}

    /** Explicit text fallback roots (preserve raw input). Use gatewayFeature for native trees. */
    public static HostFeature feature(ProxyServer proxy, Object plugin, List<String> labels) {
        return HostFeature.of(
            ID,
            ctx -> new Session(proxy, plugin, List.copyOf(labels), null, ctx)
        );
    }

    public static HostFeature gatewayFeature(
        ProxyServer proxy,
        Object plugin,
        String gateway,
        NamespacedKey... dependencies
    ) {
        var label = CommandNode.normalizeLabel(gateway);
        return HostFeature.of(
            ID,
            ctx -> new Session(proxy, plugin, List.of(), label, ctx),
            dependencies
        );
    }

    private static final class Session
        implements HostFeature.Session,
        BrigadierTree.Bridge<com.velocitypowered.api.command.CommandSource> {
        final ProxyServer proxy;
        final Object plugin;
        final List<String> legacyLabels;
        final String gateway;
        final HostContext ctx;
        final CommandRuntime runtime;
        final ProxyCallbackGate gate = new ProxyCallbackGate();
        final List<CommandMeta> fixed = new ArrayList<>();
        final SchedulerScope reconciles;
        final AtomicBoolean refreshQueued = new AtomicBoolean();
        final NativeRouteMounts<CommandMeta> mounts;
        RegistrationHandle<CommandService> registration;
        AutoCloseable observation;
        volatile PlayerDirectory players;
        volatile NativePlayerSessions nativeSessions;
        volatile boolean active;

        Session(
            ProxyServer proxy,
            Object plugin,
            List<String> labels,
            String gateway,
            HostContext ctx
        ) {
            this.proxy = proxy;
            this.plugin = plugin;
            this.legacyLabels = labels;
            this.gateway = gateway;
            this.ctx = ctx;
            runtime = new CommandRuntime(
                ctx.scheduler(),
                CommandLimits.defaults(),
                e -> ctx.logger().error("Command failed", e)
            );
            reconciles = ctx.scheduler().openScope(ID.child("reconcile"));
            mounts = new NativeRouteMounts<>(
                runtime,
                new NativeRouteMounts.Port<>() {
                    public Optional<CommandMeta> mount(CommandRoute route) {
                        return mountRoute(route);
                    }

                    public void unmount(CommandMeta meta) {
                        remove(meta);
                    }
                },
                e -> ctx.logger()
                    .error(
                        "Velocity native command reconciliation failed",
                        e
                    )
            );
        }

        final class Source implements CommandSource {
            final com.velocitypowered.api.command.CommandSource nativeSource;
            final PlayerId player;
            final UUID session;

            Source(com.velocitypowered.api.command.CommandSource nativeSource) {
                this.nativeSource = Objects.requireNonNull(nativeSource);
                player = nativeSource instanceof Player p ? new PlayerId(p.getUniqueId()) : null;
                var directory = players;
                var nativeLookup = nativeSessions;
                session = player == null
                    ? null
                    : nativeLookup != null
                        ? nativeLookup.sessionOf(nativeSource).orElse(null)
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
                var p = (Player) nativeSource;
                var directory = players;
                var nativeLookup = nativeSessions;
                return p.isActive()
                    && proxy.getPlayer(player.value()).orElse(null) == p
                    && (nativeLookup == null
                        || session != null
                            && nativeLookup
                                .sessionOf(nativeSource)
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
                return player == null ? "console" : player.value().toString();
            }

            public Kind kind() {
                return player != null
                    ? Kind.PLAYER
                    : nativeSource == proxy.getConsoleCommandSource()
                        ? Kind.CONSOLE
                        : Kind.OTHER;
            }

            public boolean hasPermission(String permission) {
                try {
                    return isCurrent() && nativeSource.hasPermission(permission);
                } catch (RuntimeException ex) {
                    return false;
                }
            }

            public Optional<ExecutionTarget> affinity() {
                return Optional.of(ExecutionTarget.async());
            }
        }

        @Override
        public CommandSource source(com.velocitypowered.api.command.CommandSource source) {
            return new Source(source);
        }

        @Override
        public CommandService commands() {
            return runtime;
        }

        @Override
        public void reply(
            com.velocitypowered.api.command.CommandSource original,
            CommandSource source,
            CompletionStage<CommandResult> result
        ) {
            if (!(source instanceof Source invocation) || invocation.nativeSource != original) {
                throw new IllegalArgumentException("Foreign command source");
            }
            result.whenComplete(
                (r, e) -> gate.dispatch(
                    () -> {
                        if (!invocation.isCurrent()) {
                            return;
                        }
                        var renderer = new AdventureText();
                        if (e != null) {
                            original.sendMessage(
                                renderer.render(Text.plain("Command failed."))
                            );
                            return;
                        }
                        r.messages()
                            .forEach(
                                m -> original.sendMessage(
                                    renderer.render(
                                        LegacyText.parse(
                                            m
                                        )
                                    )
                                )
                            );
                        if (!r.usage().isEmpty()) {
                            original.sendMessage(
                                renderer.render(
                                    Text.plain("Usage: " + r.usage())
                                )
                            );
                        }
                    }
                )
            );
        }

        public void start() {
            players = ctx.services().find(PlayerDirectory.class).orElse(null);
            nativeSessions = ctx.services().find(NativePlayerSessions.class).orElse(null);
            registration = ctx.services().register(CommandService.class, runtime);
            active = true;
            var manager = proxy.getCommandManager();
            if (gateway != null) {
                if (manager.hasCommand(gateway)) {
                    throw new IllegalStateException(
                        "Gateway command already registered: " + gateway
                    );
                }
                var cmd = new BrigadierCommand(BrigadierTree.gateway(gateway, this));
                var meta = manager.metaBuilder(cmd).plugin(plugin).build();
                manager.register(meta, cmd);
                fixed.add(meta);
                observation = runtime.observeRoutes(this::requestRefresh);
                mounts.reconcile();
            } else {
                var unique = new HashSet<String>();
                for (var name : legacyLabels) {
                    String label = CommandNode.normalizeLabel(name);
                    if (!unique.add(label) || manager.hasCommand(label)) {
                        throw new IllegalArgumentException("Conflicting label: " + label);
                    }
                    var meta = manager.metaBuilder(label).plugin(plugin).build();
                    manager.register(
                        meta,
                        new RawCommand() {
                            public void execute(Invocation inv) {
                                gate.dispatch(
                                    () -> {
                                        var source = source(inv.source());
                                        reply(
                                            inv.source(),
                                            source,
                                            runtime.dispatch(
                                                source,
                                                inv.alias()
                                                    + " "
                                                    + inv.arguments()
                                            )
                                        );
                                    }
                                );
                            }

                            public List<String> suggest(Invocation inv) {
                                var result = new java.util.concurrent.atomic.AtomicReference<List<String>>(List.of());
                                gate.dispatch(
                                    () -> {
                                        var raw = inv.alias() + " " + inv.arguments();
                                        int offset = raw.lastIndexOf(' ') + 1;
                                        result.set(
                                            runtime
                                                .suggest(source(inv.source()), raw)
                                                .stream()
                                                .filter(
                                                    v -> v.start() == offset
                                                        && v.end() == raw
                                                            .length()
                                                )
                                                .map(CommandSuggestion::replacement)
                                                .toList()
                                        );
                                    }
                                );
                                return result.get();
                            }
                        }
                    );
                    fixed.add(meta);
                }
            }
        }

        Optional<CommandMeta> mountRoute(CommandRoute route) {
            var manager = proxy.getCommandManager();
            var labels = new LinkedHashSet<>(route.labels());
            if (route.id().toString().matches("[a-z0-9_.-]+:[a-z0-9_.-]+")) {
                labels.add(route.id().toString());
            }
            if (labels.stream().anyMatch(manager::hasCommand)) {
                ctx.logger()
                    .warn(
                        "Velocity native command label conflict: "
                            + labels
                            + "; use /"
                            + gateway
                    );
                return Optional.empty();
            }
            var tree = BrigadierTree.build(route, route.tree().literal(), this);
            var command = new BrigadierCommand(tree);
            labels.remove(route.tree().literal());
            var meta = manager.metaBuilder(command)
                .plugin(plugin)
                .aliases(labels.toArray(String[]::new))
                .build();
            try {
                manager.register(meta, command);
                return Optional.of(meta);
            } catch (RuntimeException failure) {
                remove(meta);
                throw failure;
            }
        }

        void remove(CommandMeta meta) {
            var manager = proxy.getCommandManager();
            for (var label : meta.getAliases()) {
                if (manager.getCommandMeta(label) == meta) {
                    manager.unregister(label);
                }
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
                                    ctx.logger().error("Velocity refresh rejected", error);
                                }
                            }
                        }
                    );
            } catch (RuntimeException e) {
                refreshQueued.set(false);
                if (active) {
                    ctx.logger().error("Velocity refresh rejected", e);
                }
            }
        }

        @Override
        public void quiesce() throws Exception {
            active = false;
            gate.seal();
            if (observation != null) {
                observation.close();
                observation = null;
            }
            reconciles.close();
            mounts.close();
            fixed.forEach(this::remove);
            fixed.clear();
            if (!gate.awaitIdle(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Velocity callbacks outstanding");
            }
            runtime.close();
        }

        @Override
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
