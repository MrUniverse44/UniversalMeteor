package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.Message;
import com.hypixel.hytale.server.core.command.system.AbstractCommand;
import com.hypixel.hytale.server.core.command.system.CommandManager;
import com.hypixel.hytale.server.core.command.system.CommandRegistration;
import com.hypixel.hytale.server.core.command.system.CommandSender;
import com.hypixel.hytale.server.core.console.ConsoleSender;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.util.*;
import java.util.concurrent.*;

/** Actual Hytale command registration using a stable gateway for neutral dynamic routes. */
public final class HytaleCommands implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:hytale-commands");
    private final PluginBase plugin;
    private final HostContext context;
    private final String label;
    private final CommandRuntime commands;
    private final SchedulerScope replies;
    private final HytalePresence presence;
    private RegistrationHandle<CommandService> registration;
    private CommandRegistration nativeRegistration;
    private volatile boolean active;

    private HytaleCommands(PluginBase plugin, HostContext context, String label) {
        this.plugin = Objects.requireNonNull(plugin);
        this.context = Objects.requireNonNull(context);
        this.label = label;
        presence = context.services().find(HytalePresence.class).orElseThrow();
        commands = new CommandRuntime(
            context.scheduler(),
            CommandLimits.defaults(),
            error -> context.logger().error("Hytale command failed", error)
        );
        replies = context.scheduler().openScope(ID.child("reply"));
    }

    public static HostFeature feature(PluginBase plugin, String label) {
        var normalized = CommandNode.normalizeLabel(label);
        return HostFeature.of(
            ID,
            ctx -> new HytaleCommands(plugin, ctx, normalized),
            HytalePresence.ID
        );
    }

    @Override
    public void start() {
        var manager = CommandManager.get();
        if (manager.resolveCommand(label) != null) {
            throw new IllegalStateException("Hytale command name already registered: " + label);
        }
        registration = context.services().register(CommandService.class, commands);
        active = true;
        nativeRegistration = plugin.getCommandRegistry()
            .registerCommand(
                new AbstractCommand(label, "Meteor command gateway") {
                    {
                        setAllowsExtraArguments(true);
                        requireNoPermission();
                    }

                    @Override
                    protected CompletableFuture<Void> execute(
                        com.hypixel.hytale.server.core.command.system.CommandContext ctx
                    ) {
                        if (!active) {
                            return CompletableFuture.completedFuture(null);
                        }
                        var source = new Source(ctx.sender());
                        String raw = tail(ctx.getInputString(), label);
                        if (raw.isBlank()) {
                            source.reply(
                                CommandResult.success(
                                    "Usage: /"
                                        + label
                                        + " <Meteor command>"
                                )
                            );
                            return CompletableFuture.completedFuture(null);
                        }
                        // The runtime is the authoritative parser. No manufactured
                        // Hytale client codecs.
                        return commands.dispatch(source, raw)
                            .handle(
                                (result, error) -> {
                                    if (error != null) {
                                        source.reply(
                                            CommandResult.of(
                                                CommandStatus.FAILED,
                                                "Command failed."
                                            )
                                        );
                                    } else {
                                        source.reply(result);
                                    }
                                    return (Void) null;
                                }
                            )
                            .toCompletableFuture();
                    }
                }
            );
    }

    static String tail(String input, String label) {
        String value = Objects.requireNonNull(input).stripLeading();
        if (value.startsWith("/")) {
            value = value.substring(1);
        }
        int i = 0;
        while (i < value.length() && !Character.isWhitespace(value.charAt(i))) {
            i++;
        }
        return value.substring(0, i).equalsIgnoreCase(label)
            ? value.substring(i).stripLeading()
            : value;
    }

    private final class Source implements CommandSource {
        private final CommandSender sender;
        private final PlayerRef player;
        private final UUID session;
        private final Thread admission = Thread.currentThread();

        Source(CommandSender sender) {
            this.sender = Objects.requireNonNull(sender);
            player = sender instanceof PlayerRef ref ? ref : null;
            session = player == null
                ? null
                : presence.session(player)
                    .map(HytalePresence.Player::session)
                    .orElse(null);
        }

        @Override
        public String identity() {
            return player == null ? sender.getUsername() : player.getUuid().toString();
        }

        @Override
        public Kind kind() {
            return player != null
                ? Kind.PLAYER
                : sender == ConsoleSender.INSTANCE ? Kind.CONSOLE : Kind.OTHER;
        }

        @Override
        public boolean isCurrent() {
            return active
                && (player == null
                    ? kind() == Kind.CONSOLE
                    : session != null && presence.current(player, session));
        }

        @Override
        public Optional<ExecutionTarget> affinity() {
            return Optional.of(
                player == null
                    ? ExecutionTarget.async()
                    : ExecutionTarget.entity(player.getUuid())
            );
        }

        @Override
        public boolean hasPermission(String permission) {
            if (!isCurrent()) {
                return false;
            }
            if (player != null
                && Thread.currentThread() != admission
                && !context.scheduler().isOn(ExecutionTarget.entity(player.getUuid()))) {
                return false;
            }
            return sender.hasPermission(permission);
        }

        void reply(CommandResult result) {
            if (!isCurrent()) {
                return;
            }
            Runnable send = () -> {
                if (!isCurrent()) {
                    return;
                }
                result.messages().forEach(m -> sender.sendMessage(Message.raw(m)));
                if (!result.usage().isBlank()) {
                    sender.sendMessage(Message.raw("Usage: " + result.usage()));
                }
            };
            if (player == null) {
                send.run();
                return;
            }
            try {
                replies.execute(ExecutionTarget.entity(player.getUuid()), send);
            } catch (RuntimeException rejected) {
                if (active) {
                    context.logger().warn("Hytale command reply retired", rejected);
                }
            }
        }
    }

    @Override
    public void quiesce() {
        active = false;
        if (nativeRegistration != null && nativeRegistration.isRegistered()) {
            nativeRegistration.unregister();
        }
        commands.close();
        replies.close();
    }

    @Override
    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
    }
}
