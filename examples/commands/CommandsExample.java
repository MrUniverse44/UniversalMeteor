import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.commands.runtime.*;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.util.concurrent.TimeUnit;

public final class CommandsExample {
    public static void main(String[] args) throws Exception {
        var owner = NamespacedKey.parse("demo:commands");
        var count = ArgumentKey.of("count", Integer.class);
        var enabled = ArgumentKey.of("enabled", Boolean.class);
        var source = new CommandSource() {
            public String identity() {
                return "console";
            }

            public Kind kind() {
                return Kind.CONSOLE;
            }

            public boolean hasPermission(String permission) {
                return permission.equals("demo.run");
            }
        };
        try (var executor = TaskExecutor.io("commands-example", TaskLimits.of(4, 16));
            var scheduler = new ManagedPlatformScheduler(
                new CoreAsyncDispatch(executor, owner),
                SchedulerLimits.of(16, 8)
            );
            var runtime = new CommandRuntime(scheduler, CommandLimits.defaults());
            var scope = runtime.openScope(owner)) {
            var root = CommandNode.literal("demo")
                .aliases("d")
                .permission("demo.run")
                .child(
                    CommandNode.literal("run")
                        .executes(
                            CommandExecution.async(),
                            context -> {
                                if (!Thread.currentThread().isVirtual()) {
                                    throw new AssertionError(
                                        "expected virtual thread"
                                    );
                                }
                                return CommandResult.success(
                                    context.argument(count)
                                        + ":"
                                        + context.optional(enabled)
                                            .orElse(false)
                                );
                            },
                            Argument.required(
                                count,
                                ArgumentTypes.integer(1, 100)
                            ),
                            Argument.optional(
                                enabled,
                                ArgumentTypes.BOOLEAN
                            )
                        )
                        .build()
                )
                .build();
            try (var registration = scope.register(
                new CommandDefinition(NamespacedKey.parse("demo:runner"), root)
            )) {
                var complete = runtime.suggest(source, "/d run 4 t");
                if (complete.size() != 1 || !complete.getFirst().replacement().equals("true")) {
                    throw new AssertionError(complete);
                }
                var result = runtime.dispatch(source, "/d run 4 true")
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
                if (!result.successful()
                    || !result.messages().equals(java.util.List.of("4:true"))) {
                    throw new AssertionError(result);
                }
                var invalid = runtime.dispatch(source, "demo:runner run 0")
                    .toCompletableFuture()
                    .get(5, TimeUnit.SECONDS);
                if (invalid.status() != CommandStatus.INVALID_ARGUMENT) {
                    throw new AssertionError(invalid);
                }
            }
            if (!runtime.routes().routes().isEmpty()) {
                throw new AssertionError("registration not withdrawn");
            }
        }
        System.out.println(
            "Commands example: typed arguments, aliases, completion, virtual dispatch and scoped route retirement OK"
        );
    }
}
