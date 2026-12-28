package me.blueslime.meteor.standalone.commands;

import me.blueslime.meteor.commands.api.CommandService;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.standalone.core.*;
import java.util.Objects;

/** Command service and console feature using the exact Standalone scheduler. */
public final class StandaloneCommands {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:standalone-commands");

    private StandaloneCommands() {}

    public static StandaloneFeature feature() {
        return StandaloneFeature.of(
            ID,
            context -> {
                var defaults = CommandLimits.defaults();
                var limits = new CommandLimits(
                    defaults.maxRoots(),
                    defaults.maxNodesPerTree(),
                    defaults.maxDepth(),
                    defaults.maxInputChars(),
                    defaults.maxTokens(),
                    defaults.maxSuggestions(),
                    defaults.maxOutstanding(),
                    defaults.maxPerScope(),
                    context.settings().shutdownTimeout()
                );
                return new Session(context, limits);
            }
        );
    }

    public static StandaloneFeature feature(CommandLimits limits) {
        Objects.requireNonNull(limits);
        return StandaloneFeature.of(ID, context -> new Session(context, limits));
    }

    private static final class Session implements StandaloneFeature.Session {
        final CommandRuntime commands;
        final RegistrationHandle<CommandService> commandRegistration;
        final RegistrationHandle<StandaloneConsole> consoleRegistration;

        Session(StandaloneContext context, CommandLimits limits) {
            commands = new CommandRuntime(
                context.scheduler(),
                limits,
                error -> context.logger().error("Command callback failed", error)
            );
            RegistrationHandle<CommandService> registered = null;
            try {
                registered = context.services().register(CommandService.class, commands);
                consoleRegistration = context.services()
                    .register(
                        StandaloneConsole.class,
                        new StandaloneConsole(commands, context.scheduler())
                    );
                commandRegistration = registered;
            } catch (RuntimeException failure) {
                if (registered != null) {
                    registered.close();
                }
                try {
                    commands.close();
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
                throw failure;
            }
        }

        @Override
        public void quiesce() {
            commands.close();
        }

        @Override
        public void close() {
            quiesce();
            consoleRegistration.close();
            commandRegistration.close();
        }
    }
}
