package me.blueslime.meteor.bukkit.commands;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.players.api.NativePlayerSessions;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.text.legacy.LegacyText;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Predicate;

/**
 * Common owned Bukkit command runtime. Native permission access is permitted only on the actual
 * sender owner lane, and queued commands fence UUID session replacement. A permission-restricted
 * command dispatched to an arbitrary async/region lane fails closed rather than using a potentially
 * revoked permission snapshot.
 */
public final class BukkitCommandSession implements HostFeature.Session {
    private final Plugin plugin;
    private final HostContext context;
    private final CommandRuntime runtime;
    private final SchedulerScope replies;
    private final Predicate<CommandSender> ownsSender;
    private volatile PlayerDirectory players;
    private volatile NativePlayerSessions nativeSessions;
    private volatile boolean active;
    private RegistrationHandle<CommandService> registration;

    public BukkitCommandSession(
        Plugin plugin,
        HostContext context,
        NamespacedKey owner,
        Predicate<CommandSender> ownsSender
    ) {
        this.plugin = Objects.requireNonNull(plugin);
        this.context = Objects.requireNonNull(context);
        this.ownsSender = Objects.requireNonNull(ownsSender);
        runtime = new CommandRuntime(
            context.scheduler(),
            CommandLimits.defaults(),
            e -> context.logger().error("Command failed", e)
        );
        replies = context.scheduler().openScope(owner.child("replies"));
    }

    @Override
    public void start() {
        players = context.services().find(PlayerDirectory.class).orElse(null);
        nativeSessions = context.services().find(NativePlayerSessions.class).orElse(null);
        registration = context.services().register(CommandService.class, runtime);
        active = true;
    }

    public CommandService commands() {
        return runtime;
    }

    public boolean active() {
        return active;
    }

    public CommandSource source(CommandSender sender) {
        Objects.requireNonNull(sender);
        if (sender instanceof Player player) {
            var id = new PlayerId(player.getUniqueId());
            var directory = players;
            var sessions = nativeSessions;
            var token = sessions != null
                ? sessions.sessionOf(player).orElse(null)
                : directory == null
                    ? null
                    : directory.find(id).map(s -> s.session()).orElse(null);
            return new Source(
                sender,
                id.value().toString(),
                CommandSource.Kind.PLAYER,
                ExecutionTarget.entity(id.value()),
                id,
                token
            );
        }
        var kind = sender instanceof RemoteConsoleCommandSender
            ? CommandSource.Kind.REMOTE
            : sender instanceof ConsoleCommandSender
                ? CommandSource.Kind.CONSOLE
                : CommandSource.Kind.OTHER;
        return new Source(sender, sender.getName(), kind, ExecutionTarget.global(), null, null);
    }

    private final class Source implements CommandSource {
        private final CommandSender nativeSender;
        private final String identity;
        private final Kind kind;
        private final ExecutionTarget execution;
        private final PlayerId player;
        private final UUID token;

        Source(
            CommandSender nativeSender,
            String identity,
            Kind kind,
            ExecutionTarget execution,
            PlayerId player,
            UUID token
        ) {
            this.nativeSender = nativeSender;
            this.identity = identity;
            this.kind = kind;
            this.execution = execution;
            this.player = player;
            this.token = token;
        }

        @Override
        public String identity() {
            return identity;
        }

        @Override
        public Kind kind() {
            return kind;
        }

        @Override
        public Optional<ExecutionTarget> affinity() {
            return Optional.of(execution);
        }

        @Override
        public boolean hasPermission(String permission) {
            // No Bukkit/Paper permission calls from a foreign region or virtual thread.
            try {
                return isCurrent()
                    && ownsSender.test(nativeSender)
                    && nativeSender.hasPermission(permission);
            } catch (RuntimeException failure) {
                return false;
            }
        }

        @Override
        public boolean isCurrent() {
            if (!active) {
                return false;
            }
            if (player == null) {
                return kind != Kind.OTHER || ownsSender.test(nativeSender);
            }
            try {
                var directory = players;
                if (directory != null) {
                    if (token == null
                        || directory
                            .find(player)
                            .filter(snapshot -> snapshot.session().equals(token))
                            .isEmpty()) {
                        return false;
                    }
                    // If already on an owning lane, also verify the native sender is still online.
                    if (ownsSender.test(nativeSender)) {
                        var sessions = nativeSessions;
                        return ((Player) nativeSender).isOnline()
                            && (sessions == null
                                || sessions.sessionOf(nativeSender)
                                    .filter(token::equals)
                                    .isPresent());
                    }
                    return true; // detached exact session only. Native permissions still denied off
                                 // lane
                }
                // Optional embedded classic host with no PlayerDirectory: fail closed off native
                // lane.
                if (!ownsSender.test(nativeSender)) {
                    return false;
                }
                return ((Player) nativeSender).isOnline()
                    && plugin.getServer().getPlayer(player.value()) == nativeSender;
            } catch (RuntimeException failure) {
                return false;
            }
        }
    }

    public void reply(
        CommandSender original,
        CommandSource source,
        CompletionStage<CommandResult> result
    ) {
        if (!(source instanceof Source nativeSource) || nativeSource.nativeSender != original) {
            throw new IllegalArgumentException("Foreign invocation");
        }
        result.whenComplete(
            (reply, error) -> {
                if (!active) {
                    return;
                }
                try {
                    replies.execute(
                        nativeSource.execution,
                        () -> {
                            if (!active
                                || !nativeSource.isCurrent()
                                || !ownsSender.test(original)) {
                                return;
                            }
                            if (error != null) {
                                original.sendMessage("Command failed.");
                                return;
                            }
                            var renderer = new LegacyText(true);
                            reply.messages()
                                .forEach(
                                    m -> original.sendMessage(
                                        renderer.render(
                                            LegacyText.parse(m)
                                        )
                                    )
                                );
                            if (!reply.usage().isEmpty()) {
                                original.sendMessage("Usage: " + reply.usage());
                            }
                        }
                    );
                } catch (RuntimeException failure) {
                    if (active) {
                        context.logger().error("Command reply rejected", failure);
                    }
                }
            }
        );
    }

    @Override
    public void quiesce() {
        active = false;
        runtime.close();
        replies.close();
    }

    @Override
    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
        players = null;
        nativeSessions = null;
    }
}
