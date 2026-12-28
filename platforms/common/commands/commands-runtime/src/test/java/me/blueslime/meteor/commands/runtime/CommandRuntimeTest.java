package me.blueslime.meteor.commands.runtime;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import org.junit.jupiter.api.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.commands.api.CommandStatus.*;

class CommandRuntimeTest {
    static final NamespacedKey OWNER = NamespacedKey.parse("demo:owner");
    static final ExecutionTarget ENTITY = ExecutionTarget.entity(UUID.randomUUID());
    static final ArgumentKey<String> TEXT = ArgumentKey.of("text", String.class);
    static final ArgumentKey<Integer> COUNT = ArgumentKey.of("count", Integer.class);
    static final ArgumentKey<Boolean> ENABLED = ArgumentKey.of("enabled", Boolean.class);

    static class Source implements CommandSource {
        final Set<String> granted = ConcurrentHashMap.newKeySet();
        final Kind kind;
        final Optional<ExecutionTarget> target;

        Source(Kind kind, ExecutionTarget target) {
            this.kind = kind;
            this.target = Optional.ofNullable(target);
        }

        public String identity() {
            return "source";
        }

        public Kind kind() {
            return kind;
        }

        public boolean hasPermission(String permission) {
            return granted.contains(permission);
        }

        public Optional<ExecutionTarget> affinity() {
            return target;
        }
    }

    static class Fake implements SchedulerDispatch {
        record Pending(
            ExecutionTarget target,
            Runnable run,
            Consumer<Throwable> reject,
            AtomicBoolean cancelled
        ) {}

        final List<Pending> jobs = new CopyOnWriteArrayList<>();
        final ThreadLocal<ExecutionTarget> local = new ThreadLocal<>();
        final AtomicInteger closes = new AtomicInteger();

        public boolean supports(ExecutionTarget t, ScheduleDelay d) {
            return t.kind() != ExecutionTarget.Kind.ASYNC;
        }

        public boolean isOn(ExecutionTarget t) {
            return t.equals(local.get());
        }

        public Ticket dispatch(
            ExecutionTarget t,
            ScheduleDelay delay,
            Runnable run,
            Consumer<Throwable> reject
        ) {
            var job = new Pending(t, run, reject, new AtomicBoolean());
            jobs.add(job);
            return () -> job.cancelled.set(true);
        }

        void run(int index) {
            var job = jobs.get(index);
            local.set(job.target);
            try {
                job.run.run();
            } finally {
                local.remove();
            }
        }

        public void close() {
            closes.incrementAndGet();
        }
    }

    Fake fake;
    TaskExecutor worker;
    ManagedPlatformScheduler scheduler;
    CommandRuntime commands;
    CommandScope scope;
    Source player;
    List<Throwable> diagnostics;

    @BeforeEach
    void setup() {
        fake = new Fake();
        worker = TaskExecutor.io("commands-test", TaskLimits.of(4, 32));
        var async = new CoreAsyncDispatch(worker, OWNER);
        scheduler = new ManagedPlatformScheduler(
            new RoutingSchedulerDispatch(
                Map.of(
                    ExecutionTarget.Kind.GLOBAL,
                    fake,
                    ExecutionTarget.Kind.ENTITY,
                    fake,
                    ExecutionTarget.Kind.REGION,
                    fake,
                    ExecutionTarget.Kind.ASYNC,
                    async
                )
            ),
            SchedulerLimits.of(64, 32)
        );
        diagnostics = new CopyOnWriteArrayList<>();
        commands = new CommandRuntime(
            scheduler,
            new CommandLimits(64, 32, 8, 256, 16, 10, 16, 8, Duration.ofMillis(100)),
            diagnostics::add
        );
        scope = commands.openScope(OWNER);
        player = new Source(CommandSource.Kind.PLAYER, ENTITY);
    }

    @AfterEach
    void teardown() {
        try {
            commands.close();
        } finally {
            try {
                scheduler.close();
            } finally {
                worker.close();
            }
        }
    }

    static CommandDefinition def(String id, CommandNode root) {
        return new CommandDefinition(NamespacedKey.parse("test:" + id), root);
    }

    static CommandNode simple(String label, CommandExecution policy, CommandHandler handler) {
        return CommandNode.literal(label).executes(policy, handler).build();
    }

    static CommandResult await(CompletionStage<CommandResult> stage) throws Exception {
        return stage.toCompletableFuture().get(3, TimeUnit.SECONDS);
    }

    private List<String> replacements(String input) {
        return commands.suggest(player, input).stream()
            .map(CommandSuggestion::replacement)
            .toList();
    }

    @Test
    void namespacedAliasesNestedArgumentsAndQuotedInput() throws Exception {
        var send = CommandNode.literal("send")
            .aliases("s")
            .executes(
                CommandExecution.caller(),
                c -> CommandResult.success(
                    c.argument(COUNT) + ":" + c.argument(TEXT)
                ),
                Argument.required(COUNT, ArgumentTypes.integer(1, 10)),
                Argument.greedy(TEXT, true)
            )
            .build();
        scope.register(
            def("messages", CommandNode.literal("message").aliases("msg").child(send).build())
        );
        assertEquals(
            List.of("4:hello world friend"),
            await(
                commands.dispatch(
                    player,
                    " /MSG S 4 "
                        + (char) 34
                        + "hello world"
                        + (char) 34
                        + " friend"
                )
            )
                .messages()
        );
        assertEquals(
            List.of("2:one two"),
            await(commands.dispatch(player, "test:messages send 2 one" + (char) 92 + " two"))
                .messages()
        );
        assertEquals(
            INVALID_ARGUMENT,
            await(commands.dispatch(player, "/msg send 12 nope")).status()
        );
        assertEquals(INCOMPLETE, await(commands.dispatch(player, "/msg send 1")).status());
        assertEquals(UNKNOWN_SUBCOMMAND, await(commands.dispatch(player, "/msg nope")).status());
    }

    @Test
    void optionalAndEscapedQuotedTokens() throws Exception {
        scope.register(
            def(
                "say",
                CommandNode.literal("say")
                    .executes(
                        CommandExecution.caller(),
                        c -> CommandResult.success(
                            c.optional(TEXT).orElse("default")
                        ),
                        Argument.optional(TEXT, ArgumentTypes.STRING)
                    )
                    .build()
            )
        );
        assertEquals(List.of("default"), await(commands.dispatch(player, "say")).messages());
        assertEquals(
            List.of("a" + (char) 34 + "b"),
            await(
                commands.dispatch(
                    player,
                    "say " + (char) 34 + "a" + (char) 92 + (char) 34 + "b"
                        + (char) 34
                )
            )
                .messages()
        );
        assertEquals(
            List.of(""),
            await(commands.dispatch(player, "say " + (char) 34 + (char) 34)).messages()
        );
        assertEquals(
            INVALID_ARGUMENT,
            await(commands.dispatch(player, "say " + (char) 34 + "open")).status()
        );
        assertEquals(INVALID_ARGUMENT, await(commands.dispatch(player, "say one two")).status());
    }

    @Test
    void permissionsInheritedAndDeniedLiteralDoesNotFallThrough() throws Exception {
        var parseCalls = new AtomicInteger();
        ArgumentType<String> parser = v -> {
            parseCalls.incrementAndGet();
            return v;
        };
        var restricted = CommandNode.literal("admin")
            .permission("cmd.admin")
            .sources(CommandSource.Kind.PLAYER)
            .executes(CommandExecution.caller(), c -> CommandResult.success("admin"))
            .build();
        var root = CommandNode.literal("demo")
            .permission("cmd.root")
            .child(restricted)
            .executes(
                CommandExecution.caller(),
                c -> CommandResult.success(c.argument(TEXT)),
                Argument.required(TEXT, parser)
            )
            .build();
        scope.register(def("demo", root));
        assertEquals(DENIED, await(commands.dispatch(player, "demo something")).status());
        assertEquals(0, parseCalls.get());
        player.granted.add("cmd.root");
        assertEquals(DENIED, await(commands.dispatch(player, "demo ADMIN")).status());
        assertEquals(0, parseCalls.get());
        assertEquals(
            List.of("something"),
            await(commands.dispatch(player, "demo something")).messages()
        );
        player.granted.add("cmd.admin");
        assertEquals(List.of("admin"), await(commands.dispatch(player, "demo admin")).messages());
        var console = new Source(CommandSource.Kind.CONSOLE, null);
        console.granted.addAll(player.granted);
        assertEquals(DENIED, await(commands.dispatch(console, "demo admin")).status());
    }

    @Test
    void permissionFilteredRootChildSuggestionsAndHelp() throws Exception {
        var hidden = CommandNode.literal("admin")
            .aliases("secret")
            .permission("admin")
            .executes(CommandExecution.caller(), c -> CommandResult.success())
            .build();
        var publicNode = simple("list", CommandExecution.caller(), c -> CommandResult.success());
        scope.register(
            def(
                "group",
                CommandNode.literal("group")
                    .aliases("g")
                    .permission("group")
                    .child(hidden)
                    .child(publicNode)
                    .build()
            )
        );
        assertTrue(replacements("/").isEmpty());
        player.granted.add("group");
        assertEquals(List.of("g", "group"), replacements("/g"));
        assertEquals(List.of("list"), replacements("/group "));
        assertFalse(await(commands.dispatch(player, "group")).usage().contains("admin"));
        player.granted.add("admin");
        assertEquals(List.of("admin", "secret", "list"), replacements("/group "));
    }

    @Test
    void completionsUseTypedPreviousValuesAndSafeReplacements() throws Exception {
        ArgumentType<String> custom = new ArgumentType<>() {
            public String parse(String value) {
                return value;
            }

            public List<String> suggest(
                CommandSource source,
                ArgumentValues previous,
                String prefix
            ) {
                assertEquals(2, previous.require(COUNT));
                return List.of("hello world", "help", "other", "help");
            }
        };
        scope.register(
            def(
                "pick",
                CommandNode.literal("pick")
                    .executes(
                        CommandExecution.caller(),
                        c -> CommandResult.success(c.argument(TEXT)),
                        Argument.required(COUNT, ArgumentTypes.integer(0, 5)),
                        Argument.required(TEXT, custom)
                    )
                    .build()
            )
        );
        var suggestions = commands.suggest(player, "/pick 2 " + (char) 34 + "he");
        assertEquals(
            List.of("" + (char) 34 + "hello world" + (char) 34, "help"),
            suggestions.stream().map(CommandSuggestion::replacement).toList()
        );
        var first = suggestions.getFirst();
        String input = "/pick 2 " + (char) 34 + "he";
        String replaced = input.substring(0, first.start())
            + first.replacement()
            + input.substring(first.end());
        assertEquals(List.of("hello world"), await(commands.dispatch(player, replaced)).messages());
        assertTrue(commands.suggest(player, "/pick x he").isEmpty());
    }

    @Test
    void atomicBatchConflictRevisionAndIdentitySafeUnregister() throws Exception {
        var first = scope.register(
            def(
                "old",
                CommandNode.literal("old")
                    .aliases("alias")
                    .executes(
                        CommandExecution.caller(),
                        c -> CommandResult.success("old")
                    )
                    .build()
            )
        );
        long revision = commands.routes().revision();
        assertThrows(
            IllegalArgumentException.class,
            () -> scope.registerAll(
                List.of(
                    def(
                        "new",
                        simple(
                            "new",
                            CommandExecution.caller(),
                            c -> CommandResult.success()
                        )
                    ),
                    def(
                        "collision",
                        simple(
                            "alias",
                            CommandExecution.caller(),
                            c -> CommandResult.success()
                        )
                    )
                )
            )
        );
        assertEquals(revision, commands.routes().revision());
        assertEquals(UNKNOWN_COMMAND, await(commands.dispatch(player, "new")).status());
        first.close();
        assertFalse(first.isActive());
        assertTrue(commands.routes().routes().isEmpty());
        var latest = scope.register(
            def(
                "old",
                simple(
                    "alias",
                    CommandExecution.caller(),
                    c -> CommandResult.success("new")
                )
            )
        );
        first.close();
        assertTrue(latest.isActive());
        assertEquals(List.of("new"), await(commands.dispatch(player, "alias")).messages());
    }

    @Test
    void callerIsExactCallerAndAsyncUsesVirtualThread() throws Exception {
        Thread caller = Thread.currentThread();
        scope.registerAll(
            List.of(
                def(
                    "sync",
                    simple(
                        "sync",
                        CommandExecution.caller(),
                        c -> CommandResult.success(
                            "" + (Thread.currentThread() == caller)
                        )
                    )
                ),
                def(
                    "async",
                    simple(
                        "async",
                        CommandExecution.async(),
                        c -> CommandResult.success(
                            ""
                                + Thread.currentThread()
                                    .isVirtual()
                        )
                    )
                )
            )
        );
        assertEquals(List.of("true"), await(commands.dispatch(player, "sync")).messages());
        assertEquals(List.of("true"), await(commands.dispatch(player, "async")).messages());
    }

    @Test
    void sourceAffinityRechecksPermissionsOnDestination() throws Exception {
        var root = CommandNode.literal("entity")
            .permission("entity")
            .executes(
                CommandExecution.source(),
                c -> CommandResult.success("" + scheduler.isOn(ENTITY))
            )
            .build();
        scope.register(def("entity", root));
        player.granted.add("entity");
        var pending = commands.dispatch(player, "entity");
        assertEquals(ENTITY, fake.jobs.getFirst().target);
        player.granted.remove("entity");
        fake.run(0);
        assertEquals(DENIED, await(pending).status());
        player.granted.add("entity");
        var allowed = commands.dispatch(player, "entity");
        fake.run(1);
        assertEquals(List.of("true"), await(allowed).messages());
        var noTarget = new Source(CommandSource.Kind.CONSOLE, null);
        noTarget.granted.add("entity");
        assertEquals(UNSUPPORTED, await(commands.dispatch(noTarget, "entity")).status());
    }

    @Test
    void dynamicallyResolvedRegionAndNoFallback() throws Exception {
        var region = ExecutionTarget.Region.fromBlock(
            NamespacedKey.parse("minecraft:overworld"),
            -1,
            33
        );
        scope.register(
            def(
                "region",
                CommandNode.literal("region")
                    .executes(
                        CommandExecution.dynamic(
                            c -> ExecutionTarget.Region.fromBlock(
                                NamespacedKey.parse(
                                    "minecraft:overworld"
                                ),
                                c.argument(COUNT),
                                33
                            )
                        ),
                        c -> CommandResult.success("" + scheduler.isOn(region)),
                        Argument.required(COUNT, ArgumentTypes.integer(-100, 100))
                    )
                    .build()
            )
        );
        var pending = commands.dispatch(player, "region -1");
        assertEquals(region, fake.jobs.getFirst().target);
        fake.run(0);
        assertEquals(List.of("true"), await(pending).messages());
        try (var coreOnly = new ManagedPlatformScheduler(
            new CoreAsyncDispatch(worker, OWNER),
            SchedulerLimits.of(8, 4)
        );
            var runtime = new CommandRuntime(coreOnly, CommandLimits.defaults());
            var sc = runtime.openScope(OWNER)) {
            sc.register(
                def(
                    "global",
                    simple(
                        "global",
                        CommandExecution.target(ExecutionTarget.global()),
                        c -> {
                            fail("fallback");
                            return CommandResult.success();
                        }
                    )
                )
            );
            assertEquals(UNSUPPORTED, await(runtime.dispatch(player, "global")).status());
        }
    }

    @Test
    void nativeRejectionAndInternalFailureDoNotLeakDetails() throws Exception {
        scope.registerAll(
            List.of(
                def(
                    "error",
                    simple(
                        "error",
                        CommandExecution.caller(),
                        c -> {
                            throw new IllegalStateException(
                                "secret database credentials"
                            );
                        }
                    )
                ),
                def(
                    "native",
                    simple(
                        "native",
                        CommandExecution.source(),
                        c -> {
                            fail("retired entity");
                            return CommandResult.success();
                        }
                    )
                )
            )
        );
        var result = await(commands.dispatch(player, "error"));
        assertEquals(FAILED, result.status());
        assertFalse(result.messages().toString().contains("secret"));
        assertEquals(1, diagnostics.size());
        var nativeCall = commands.dispatch(player, "native");
        fake.jobs.getFirst().reject.accept(new IllegalStateException("retired"));
        assertEquals(FAILED, await(nativeCall).status());
        fake.run(0);
    }

    @Test
    void queuedOwnerCancellationAndOtherOwnerIsolation() throws Exception {
        var other = commands.openScope(OWNER);
        scope.register(
            def(
                "queued",
                simple(
                    "queued",
                    CommandExecution.source(),
                    c -> {
                        fail("late");
                        return CommandResult.success();
                    }
                )
            )
        );
        other.register(
            def(
                "other",
                simple(
                    "other",
                    CommandExecution.caller(),
                    c -> CommandResult.success("alive")
                )
            )
        );
        var call = commands.dispatch(player, "queued");
        scope.close();
        assertEquals(CANCELLED, await(call).status());
        fake.run(0);
        assertTrue(fake.jobs.getFirst().cancelled.get());
        assertEquals(UNKNOWN_COMMAND, await(commands.dispatch(player, "queued")).status());
        assertEquals(List.of("alive"), await(commands.dispatch(player, "other")).messages());
        other.close();
    }

    @Test
    void runningCallbackBlocksRetirementAndDoesNotInterruptNativeThread() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        scope.register(
            def(
                "slow",
                simple(
                    "slow",
                    CommandExecution.source(),
                    c -> {
                        entered.countDown();
                        release.await();
                        assertFalse(Thread.currentThread().isInterrupted());
                        return CommandResult.success("late");
                    }
                )
            )
        );
        var call = commands.dispatch(player, "slow");
        var thread = Thread.ofPlatform().start(() -> fake.run(0));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(CommandShutdownException.class, scope::close);
            assertFalse(call.toCompletableFuture().isDone());
            assertEquals(1, scope.outstanding());
            assertEquals(UNKNOWN_COMMAND, await(commands.dispatch(player, "slow")).status());
        } finally {
            release.countDown();
            thread.join(3000);
            scope.close();
        }
        assertEquals(CANCELLED, await(call).status());
        assertEquals(0, scope.outstanding());
    }

    @Test
    void parserCallbackPhysicalRetirementAndSealedAdmission() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var runs = new AtomicInteger();
        ArgumentType<String> parser = value -> {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException x) {
                throw new AssertionError(x);
            }
            return value;
        };
        scope.register(
            def(
                "parse",
                CommandNode.literal("parse")
                    .executes(
                        CommandExecution.caller(),
                        c -> {
                            runs.incrementAndGet();
                            return CommandResult.success();
                        },
                        Argument.required(TEXT, parser)
                    )
                    .build()
            )
        );
        var result = new AtomicReference<CompletionStage<CommandResult>>();
        var thread = Thread.ofPlatform().start(() -> result.set(commands.dispatch(player, "parse x")));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(CommandShutdownException.class, scope::close);
        } finally {
            release.countDown();
            thread.join(3000);
            scope.close();
        }
        assertEquals(CANCELLED, await(result.get()).status());
        assertEquals(0, runs.get());
    }

    @Test
    void commandLimitsBoundOutstandingInputAndSuggestions() throws Exception {
        scope.register(
            def(
                "wait",
                simple("wait", CommandExecution.source(), c -> CommandResult.success())
            )
        );
        var pending = new ArrayList<CompletionStage<CommandResult>>();
        for (int i = 0; i < 8; i++) {
            pending.add(commands.dispatch(player, "wait"));
        }
        assertEquals(BUSY, await(commands.dispatch(player, "wait")).status());
        assertEquals(INVALID_ARGUMENT, await(commands.dispatch(player, "x".repeat(257))).status());
        assertEquals(
            INVALID_ARGUMENT,
            await(commands.dispatch(player, "wait " + "x ".repeat(16))).status()
        );
        assertEquals(
            INVALID_ARGUMENT,
            await(commands.dispatch(player, "wait" + (char) 10)).status()
        );
        scope.close();
        for (var p : pending) {
            assertEquals(CANCELLED, await(p).status());
        }
    }

    @Test
    void callbackGateIncludesParserCompletionResolverAndHandler() throws Exception {
        var inside = new ThreadLocal<Boolean>();
        var calls = new AtomicInteger();
        var gated = commands.openScope(
            OWNER,
            new CommandCallbackGate() {
                public <T> T invoke(Callable<T> work) throws Exception {
                    inside.set(true);
                    calls.incrementAndGet();
                    try {
                        return work.call();
                    } finally {
                        inside.remove();
                    }
                }
            }
        );
        ArgumentType<String> type = new ArgumentType<>() {
            public String parse(String text) {
                assertTrue(inside.get());
                return text;
            }

            public List<String> suggest(CommandSource s, ArgumentValues a, String p) {
                assertTrue(inside.get());
                return List.of("one");
            }
        };
        gated.register(
            def(
                "gated",
                CommandNode.literal("gated")
                    .executes(
                        CommandExecution.dynamic(
                            c -> {
                                assertTrue(inside.get());
                                return ENTITY;
                            }
                        ),
                        c -> {
                            assertTrue(inside.get());
                            return CommandResult.success();
                        },
                        Argument.required(TEXT, type)
                    )
                    .build()
            )
        );
        assertEquals(List.of("one"), replacements("gated "));
        var call = commands.dispatch(player, "gated one");
        fake.run(0);
        assertEquals(SUCCESS, await(call).status());
        assertEquals(4, calls.get());
        gated.close();
    }

    @Test
    void commandCloseDoesNotCloseBorrowedScheduler() throws Exception {
        commands.close();
        assertEquals(0, fake.closes.get());
        try (var sc = scheduler.openScope(OWNER)) {
            var task = sc.submit(ExecutionTarget.async(), c -> true);
            assertTrue(task.result().toCompletableFuture().get(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void nativeGenerationRetirementIsAtomicAndObserversCanReadLatestRoutes() throws Exception {
        var notifications = new AtomicInteger();
        var mounted = new ArrayList<CommandRoute.Token>();
        var retired = new ArrayList<CommandRoute.Token>();
        try (var observer = commands.observeRoutes(
            () -> {
                commands.routes();
                notifications.incrementAndGet();
            }
        );
            var mounts = new NativeRouteMounts<CommandRoute.Token>(
                commands,
                new NativeRouteMounts.Port<>() {
                    public Optional<CommandRoute.Token> mount(CommandRoute route) {
                        mounted.add(route.token());
                        return Optional.of(route.token());
                    }

                    public void unmount(CommandRoute.Token token) {
                        retired.add(token);
                    }
                },
                diagnostics::add
            )) {
            var first = scope.register(
                def(
                    "root",
                    simple(
                        "root",
                        CommandExecution.caller(),
                        c -> CommandResult.success("old")
                    )
                )
            );
            var old = commands.routes().routes().getFirst().token();
            mounts.reconcile();
            assertEquals(Set.of(old), mounts.mounted());
            first.close();
            scope.register(
                def(
                    "root",
                    simple(
                        "root",
                        CommandExecution.caller(),
                        c -> CommandResult.success("new")
                    )
                )
            );
            var current = commands.routes().routes().getFirst().token();
            assertNotEquals(old, current);
            assertEquals(CANCELLED, await(commands.dispatch(old, player, "root")).status());
            assertTrue(commands.suggest(old, player, "ro").isEmpty());
            assertEquals(
                List.of("new"),
                await(commands.dispatch(current, player, "root")).messages()
            );
            mounts.reconcile();
            assertEquals(List.of(old, current), mounted);
            assertEquals(List.of(old), retired);
            assertEquals(3, notifications.get());
        }
        assertEquals(2, retired.size());
        assertTrue(diagnostics.isEmpty());
    }

    @Test
    void contextualArgumentsTooltipsAndRetiredSourceAreEnforced() throws Exception {
        var current = new AtomicBoolean(true);
        var source = new Source(CommandSource.Kind.PLAYER, ENTITY) {
            public boolean isCurrent() {
                return current.get();
            }
        };
        ArgumentType<String> type = new ArgumentType<>() {
            public String parse(String input) {
                throw new AssertionError("expected contextual parser");
            }

            public String parse(CommandSource s, ArgumentValues a, String input) {
                return s.identity() + ":" + a.require(COUNT) + ":" + input;
            }

            public List<ArgumentSuggestion> suggestDetailed(
                CommandSource s,
                ArgumentValues a,
                String p
            ) {
                return List.of(ArgumentSuggestion.of("hello world", "example"));
            }
        };
        scope.register(
            def(
                "context",
                CommandNode.literal("context")
                    .executes(
                        CommandExecution.source(),
                        c -> CommandResult.success(c.argument(TEXT)),
                        Argument.required(COUNT, ArgumentTypes.integer(0, 9)),
                        Argument.required(TEXT, type)
                    )
                    .build()
            )
        );
        assertEquals(
            Optional.of("example"),
            commands.suggest(source, "context 2 he").getFirst().tooltip()
        );
        var call = commands.dispatch(source, "context 2 hi");
        fake.run(0);
        assertEquals(List.of("source:2:hi"), await(call).messages());
        var retired = commands.dispatch(source, "context 2 hi");
        current.set(false);
        fake.run(1);
        assertEquals(DENIED, await(retired).status());
        assertTrue(commands.suggest(source, "context ").isEmpty());
    }
}
