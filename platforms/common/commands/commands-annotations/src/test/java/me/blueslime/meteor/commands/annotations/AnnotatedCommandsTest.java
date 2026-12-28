package me.blueslime.meteor.commands.annotations;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.CommandRuntime;
import me.blueslime.meteor.commands.runtime.CommandLimits;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnnotatedCommandsTest {
    static final NamespacedKey OWNER = NamespacedKey.parse("demo:owner");

    @Command(
        namespace = "demo",
        value = "tool",
        aliases = "tools",
        permissions = "use",
        children = Say.class
    )
    static final class Root {
        @Executor(Executor.Lane.CALLER)
        private String run(
            @Name("count") int count,
            @Name("label") @Suggestions(
                value = { "hello world" },
                tooltip = "test tooltip"
            ) Optional<String> label
        ) {
            return count + ":" + label.orElse("none");
        }
    }

    @Subcommand(value = "say", aliases = "s")
    static final class Say {
        final String prefix;

        Say(String prefix) {
            this.prefix = prefix;
        }

        @Executor(Executor.Lane.CALLER)
        private CommandResult say(
            @CommandSender CommandSource source,
            @Greedy @Name("text") String text
        ) {
            return CommandResult.success(prefix + ":" + source.identity() + ":" + text);
        }
    }

    @Command(namespace = "demo", value = "invalid")
    static final class Invalid {
        @Executor
        void one() {}

        @Executor
        void two() {}
    }

    static final class Source implements CommandSource {
        boolean permitted;

        public String identity() {
            return "player";
        }

        public Kind kind() {
            return Kind.PLAYER;
        }

        public boolean hasPermission(String permission) {
            return permitted;
        }

        public Optional<ExecutionTarget> affinity() {
            return Optional.empty();
        }
    }

    @Test
    void privateBoundHandlersFactoryOptionalGreedyAliasPermissionAndTooltips() throws Exception {
        try (var worker = TaskExecutor.io("annotation-test", TaskLimits.of(2, 8));
            var scheduler = new ManagedPlatformScheduler(
                new CoreAsyncDispatch(worker, OWNER),
                SchedulerLimits.of(16, 8)
            );
            var commands = new CommandRuntime(scheduler, CommandLimits.defaults());
            var scope = commands.openScope(OWNER)) {
            var compiler = new AnnotatedCommands(
                ArgumentRegistry.standard(),
                type -> type == Root.class ? new Root() : new Say("injected")
            );
            var source = new Source();
            try (var registration = compiler.register(scope, Root.class)) {
                assertEquals(
                    CommandStatus.DENIED,
                    commands.dispatch(source, "tool 5").toCompletableFuture().join().status()
                );
                source.permitted = true;
                assertEquals(
                    List.of("5:none"),
                    commands.dispatch(source, "tools 5")
                        .toCompletableFuture()
                        .join()
                        .messages()
                );
                assertEquals(
                    List.of("5:hello world"),
                    commands.dispatch(source, "tools 5 \"hello world\"")
                        .toCompletableFuture()
                        .join()
                        .messages()
                );
                assertEquals(
                    List.of("injected:player:hello meteor"),
                    commands.dispatch(source, "tool s hello meteor")
                        .toCompletableFuture()
                        .join()
                        .messages()
                );
                assertEquals(
                    Optional.of("test tooltip"),
                    commands.suggest(source, "tool 5 he").getFirst().tooltip()
                );
            }
            assertEquals(
                CommandStatus.UNKNOWN_COMMAND,
                commands.dispatch(source, "tool 5").toCompletableFuture().join().status()
            );
            assertThrows(IllegalArgumentException.class, () -> compiler.compile(new Invalid()));
        }
    }
}
