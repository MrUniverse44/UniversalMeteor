package me.blueslime.meteor.commands.brigadier;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.CommandRuntime;
import me.blueslime.meteor.commands.runtime.CommandLimits;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.util.*;
import java.util.concurrent.CompletionStage;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class BrigadierTreeTest {
    static final NamespacedKey OWNER = NamespacedKey.parse("demo:owner");
    static final ArgumentKey<Integer> COUNT = ArgumentKey.of("count", Integer.class);
    static final ArgumentKey<String> TEXT = ArgumentKey.of("text", String.class);

    static final class Source implements CommandSource {
        final Set<String> permissions = new HashSet<>();
        final List<CommandResult> replies = new ArrayList<>();

        public String identity() {
            return "console";
        }

        public Kind kind() {
            return Kind.CONSOLE;
        }

        public boolean hasPermission(String permission) {
            return permissions.contains(permission);
        }

        public Optional<ExecutionTarget> affinity() {
            return Optional.empty();
        }
    }

    @Test
    void realDispatcherTypedArgumentsNestedAliasesTooltipsAndRetirement() throws Exception {
        try (var worker = TaskExecutor.io("brigadier-test", TaskLimits.of(2, 8));
            var scheduler = new ManagedPlatformScheduler(
                new CoreAsyncDispatch(worker, OWNER),
                SchedulerLimits.of(16, 8)
            );
            var commands = new CommandRuntime(scheduler, CommandLimits.defaults());
            var scope = commands.openScope(OWNER)) {
            var bridge = new BrigadierTree.Bridge<Source>() {
                public CommandSource source(Source source) {
                    return source;
                }

                public CommandService commands() {
                    return commands;
                }

                public void reply(
                    Source nativeSource,
                    CommandSource source,
                    CompletionStage<CommandResult> stage
                ) {
                    nativeSource.replies.add(stage.toCompletableFuture().join());
                }
            };
            ArgumentType<String> words = new ArgumentType<>() {
                public String parse(String value) {
                    return value;
                }

                public List<ArgumentSuggestion> suggestDetailed(
                    CommandSource source,
                    ArgumentValues values,
                    String prefix
                ) {
                    assertEquals(4, values.require(COUNT));
                    return List.of(
                        ArgumentSuggestion.of("hello world", "friendly message")
                    );
                }
            };
            var child = CommandNode.literal("set")
                .aliases("s")
                .permission("edit")
                .executes(
                    CommandExecution.caller(),
                    ctx -> CommandResult.success(
                        ctx.argument(COUNT)
                            + ":"
                            + ctx.optional(TEXT).orElse("default")
                    ),
                    Argument.required(COUNT, ArgumentTypes.integer(0, 10)),
                    Argument.optional(TEXT, words)
                )
                .build();
            var definition = new CommandDefinition(
                NamespacedKey.parse("demo:tool"),
                CommandNode.literal("tool")
                    .aliases("tools")
                    .permission("use")
                    .child(child)
                    .build()
            );
            var reg = scope.register(definition);
            var route = commands.routes().routes().getFirst();
            var dispatcher = new CommandDispatcher<Source>();
            dispatcher.getRoot().addChild(BrigadierTree.build(route, "tool", bridge));
            dispatcher.getRoot().addChild(BrigadierTree.build(route, "tools", bridge));
            dispatcher.getRoot().addChild(BrigadierTree.gateway("meteor", bridge));
            var source = new Source();
            assertThrows(
                CommandSyntaxException.class,
                () -> dispatcher.execute("tool set 4", source)
            );
            source.permissions.add("use");
            assertThrows(
                CommandSyntaxException.class,
                () -> dispatcher.execute("tool set 4", source)
            );
            source.permissions.add("edit");
            assertThrows(
                CommandSyntaxException.class,
                () -> dispatcher.execute("tool set 11", source)
            );
            dispatcher.execute("tools s 4", source);
            assertEquals(List.of("4:default"), source.replies.getLast().messages());
            dispatcher.execute("tool set 4 \"hello world\"", source);
            assertEquals(List.of("4:hello world"), source.replies.getLast().messages());
            var input = "tools s 4 he";
            var suggestions = dispatcher
                .getCompletionSuggestions(dispatcher.parse(input, source))
                .join()
                .getList();
            assertEquals(1, suggestions.size());
            assertEquals("tools s 4 \"hello world\"", suggestions.getFirst().apply(input));
            assertEquals("friendly message", suggestions.getFirst().getTooltip().getString());
            dispatcher.execute("meteor demo:tool s 4", source);
            assertEquals(List.of("4:default"), source.replies.getLast().messages());
            assertNull(
                BrigadierTree.hints(route).getChild("set"),
                "Commodore cannot advertise stricter child permissions"
            );
            reg.close();
            scope.register(definition);
            assertThrows(
                CommandSyntaxException.class,
                () -> dispatcher.execute("tool set 4", source)
            );
            dispatcher.execute("meteor tool s 4", source);
            assertEquals(List.of("4:default"), source.replies.getLast().messages());
        }
    }
}
