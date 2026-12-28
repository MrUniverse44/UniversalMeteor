package me.blueslime.meteor.actions.runtime;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActionRuntimeTest {
    private final NamespacedKey owner = NamespacedKey.parse("test:actions");
    private final ExpressionRuntime expressions = ExpressionRuntime.standard();

    private ActionCompiler.Compilation compilation() {
        return new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of("number", Type.NUMBER)),
            Set.of(),
            (id, c) -> Optional.empty(),
            expressions
        );
    }

    private ActionContext ctx(UUID player) {
        return ActionContext.player(player, Map.of());
    }

    private ActionContext ctx() {
        return ctx(UUID.randomUUID());
    }

    @Test
    void stepDependentSnapshotAndOrderedTimeline() throws Exception {
        var seen = new CopyOnWriteArrayList<String>();
        var compiler = new ActionCompiler(
            List.of(
                new ActionCompiler.Definition(
                    "visual",
                    Set.of(),
                    (node, c) -> {
                        var f = c.text(node.payload());
                        return context -> {
                            String value = f.apply(context).plain();
                            return () -> {
                                assertTrue(Thread.currentThread().isVirtual());
                                seen.add(value);
                                return CompletableFuture.completedFuture(
                                    ActionInstruction.Result.CONTINUE
                                );
                            };
                        };
                    },
                    true
                )
            )
        );
        String slot = "$" + "{number}";
        var plan = compiler.compile(
            List.of(
                "<set-variable name=number value=1>",
                "<visual at=100ms>" + slot,
                "<set-variable name=number value=2>",
                "<visual at=100ms>" + slot,
                "<join>",
                "<visual if='number < 0'> never",
                "stop:",
                "visual: after stop"
            ),
            compilation()
        );
        try (var io = TaskExecutor.io("test", TaskLimits.of(1, 8));
            var runtime = new ActionRuntime(io, owner, expressions, 4, Duration.ofSeconds(2))) {
            var context = ctx();
            var result = runtime.execute(plan, context)
                .result()
                .toCompletableFuture()
                .get(2, TimeUnit.SECONDS);
            assertEquals(ActionExecution.State.STOPPED, result.state());
            assertEquals(List.of("1", "2"), seen);
            assertEquals(6, result.executed());
            assertEquals(1, result.skipped());
            assertEquals(
                ActionExecution.State.REJECTED,
                runtime.execute(plan, context).result().toCompletableFuture().join().state()
            );
        }
    }

    @Test
    void timedEffectDoesNotOccupyWorkerOrBlockSourceAndJoinDoesWait() throws Exception {
        var effect = new CompletableFuture<ActionInstruction.Result>();
        var entered = new CountDownLatch(1);
        var source = new CountDownLatch(1);
        var joined = new CountDownLatch(1);
        var compiler = new ActionCompiler(
            List.of(
                new ActionCompiler.Definition(
                    "pending",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        entered.countDown();
                        return effect;
                    }
                ),
                new ActionCompiler.Definition(
                    "source",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        source.countDown();
                        return CompletableFuture
                            .completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                    }
                ),
                new ActionCompiler.Definition(
                    "joined",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        joined.countDown();
                        return CompletableFuture
                            .completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                    }
                )
            )
        );
        try (var io = TaskExecutor.io("test", TaskLimits.of(1, 8));
            var runtime = new ActionRuntime(io, owner, expressions, 4, Duration.ofSeconds(3))) {
            var execution = runtime.execute(
                compiler.compile(
                    List.of("<pending at=0ms>", "source:", "join:", "joined:"),
                    compilation()
                ),
                ctx()
            );
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            assertTrue(source.await(1, TimeUnit.SECONDS));
            assertEquals(1, joined.getCount());
            assertFalse(execution.result().toCompletableFuture().isDone());
            // One worker is enough for a second independent invocation while the timed stage is
            // unresolved.
            var other = runtime.execute(compiler.compile(List.of("noop:"), compilation()), ctx());
            assertEquals(
                ActionExecution.State.COMPLETED,
                other.result().toCompletableFuture().get(1, TimeUnit.SECONDS).state()
            );
            effect.complete(ActionInstruction.Result.CONTINUE);
            assertEquals(
                ActionExecution.State.COMPLETED,
                execution.result().toCompletableFuture().get(1, TimeUnit.SECONDS).state()
            );
            assertEquals(0, joined.getCount());
        } finally {
            effect.complete(ActionInstruction.Result.CONTINUE);
        }
    }

    @Test
    void cancellingWaitingInvocationRetainsPlayerLaneUntilPhysicalRetirement() throws Exception {
        var waiting = new CompletableFuture<ActionInstruction.Result>();
        var entered = new CountDownLatch(1);
        var successor = new CountDownLatch(1);
        var compiler = new ActionCompiler(
            List.of(
                new ActionCompiler.Definition(
                    "block",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        entered.countDown();
                        return waiting;
                    }
                ),
                new ActionCompiler.Definition(
                    "successor",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        successor.countDown();
                        return CompletableFuture
                            .completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                    }
                )
            )
        );
        try (var io = TaskExecutor.io("test", TaskLimits.of(1, 8));
            var runtime = new ActionRuntime(io, owner, expressions, 4, Duration.ofSeconds(5))) {
            UUID player = UUID.randomUUID();
            var context = ctx(player);
            var execution = runtime.execute(
                compiler.compile(
                    List.of("block:", "<set-variable name=number value=9>"),
                    compilation()
                ),
                context
            );
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var queued = runtime.execute(
                compiler.compile(List.of("successor:"), compilation()),
                ctx(player)
            );
            assertTrue(execution.cancel());
            assertEquals(
                ActionExecution.State.CANCELLED,
                execution.result().toCompletableFuture().get(2, TimeUnit.SECONDS).state()
            );
            assertFalse(context.variables().containsKey("number"));
            assertEquals(2, runtime.active());
            assertEquals(1, successor.getCount());
            waiting.complete(ActionInstruction.Result.CONTINUE);
            assertEquals(
                ActionExecution.State.COMPLETED,
                queued.result().toCompletableFuture().get(2, TimeUnit.SECONDS).state()
            );
            assertTrue(runtime.awaitRetirement(Duration.ofSeconds(1)));
        } finally {
            waiting.complete(ActionInstruction.Result.CONTINUE);
        }
    }

    @Test
    void awaitAtAndFailureAndPendingDeadline() throws Exception {
        var seen = new CopyOnWriteArrayList<String>();
        var compiler = new ActionCompiler(
            List.of(
                new ActionCompiler.Definition(
                    "visual",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        seen.add(n.payload());
                        return CompletableFuture
                            .completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                    }
                ),
                new ActionCompiler.Definition(
                    "fail",
                    Set.of(),
                    (n, c) -> ctx -> () -> CompletableFuture.failedFuture(
                        new IllegalStateException(
                            "boom"
                        )
                    )
                )
            )
        );
        try (var io = TaskExecutor.io("test", TaskLimits.of(1, 4));
            var runtime = new ActionRuntime(io, owner, expressions, 4, Duration.ofSeconds(2))) {
            var result = runtime.execute(
                compiler.compile(
                    List.of("<visual await-at=30ms>first", "visual:second"),
                    compilation()
                ),
                ctx()
            )
                .result()
                .toCompletableFuture()
                .get(2, TimeUnit.SECONDS);
            assertEquals(ActionExecution.State.COMPLETED, result.state());
            assertEquals(List.of("first", "second"), seen);
            var failure = runtime.execute(compiler.compile(List.of("fail:"), compilation()), ctx())
                .result()
                .toCompletableFuture()
                .get(2, TimeUnit.SECONDS);
            assertEquals(ActionExecution.State.FAILED, failure.state());
            assertTrue(failure.failure().isPresent());
        }
        try (var io = TaskExecutor.io("deadline", TaskLimits.of(1, 4));
            var runtime = new ActionRuntime(io, owner, expressions, 1, Duration.ofMillis(100))) {
            var x = runtime.execute(
                compiler.compile(List.of("<visual at=3s>too late"), compilation()),
                ctx()
            );
            assertEquals(
                ActionExecution.State.FAILED,
                x.result().toCompletableFuture().get(2, TimeUnit.SECONDS).state()
            );
            assertTrue(runtime.awaitRetirement(Duration.ofSeconds(1)));
            assertEquals(List.of("first", "second"), seen);
        }
    }

    @Test
    void queuedCoalesceDoesNotCancelRunningInvocation() throws Exception {
        var blocker = new CompletableFuture<ActionInstruction.Result>();
        var entered = new CountDownLatch(1);
        var seen = new CopyOnWriteArrayList<String>();
        var compiler = new ActionCompiler(
            List.of(
                new ActionCompiler.Definition(
                    "hold",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        entered.countDown();
                        return blocker;
                    }
                ),
                new ActionCompiler.Definition(
                    "print",
                    Set.of(),
                    (n, c) -> ctx -> () -> {
                        seen.add(n.payload());
                        return CompletableFuture
                            .completedFuture(
                                ActionInstruction.Result.CONTINUE
                            );
                    }
                )
            )
        );
        try (var io = TaskExecutor.io("coal", TaskLimits.of(2, 8));
            var runtime = new ActionRuntime(io, owner, expressions, 4, 2, Duration.ofSeconds(3))) {
            var opts = ActionExecutionOptions.coalesce("inventory", "refresh");
            var running = runtime.execute(compiler.compile(List.of("hold:"), compilation()), ctx(), opts);
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            var stale = runtime.execute(
                compiler.compile(List.of("print:old"), compilation()),
                ctx(),
                opts
            );
            var fresh = runtime.execute(
                compiler.compile(List.of("print:new"), compilation()),
                ctx(),
                opts
            );
            assertEquals(
                ActionExecution.State.CANCELLED,
                stale.result().toCompletableFuture().get(1, TimeUnit.SECONDS).state()
            );
            assertFalse(running.result().toCompletableFuture().isDone());
            blocker.complete(ActionInstruction.Result.CONTINUE);
            assertEquals(
                ActionExecution.State.COMPLETED,
                fresh.result().toCompletableFuture().get(1, TimeUnit.SECONDS).state()
            );
            assertEquals(List.of("new"), seen);
        } finally {
            blocker.complete(ActionInstruction.Result.CONTINUE);
        }
    }
}
