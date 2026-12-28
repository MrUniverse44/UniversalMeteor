package me.blueslime.meteor.examples;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.ActionCompiler;
import me.blueslime.meteor.actions.runtime.ActionRuntime;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Run SDK-free on Java 25 with actions-runtime and actions-compiler dependencies. */
public final class ActionPlanExample {
    public static void main(String[] args) throws Exception {
        var expressions = ExpressionRuntime.standard();
        var compilation = new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of("hits", Expression.Type.NUMBER)),
            Set.of(),
            (key, ctx) -> Optional.empty(),
            expressions
        );
        var print = new ActionCompiler.Definition(
            "print",
            Set.of(),
            (node, c) -> {
                var template = c.text(node.payload());
                return context -> {
                    String prepared = template.apply(context).plain();
                    return () -> {
                        System.out.println(prepared);
                        return CompletableFuture.completedFuture(
                            ActionInstruction.Result.CONTINUE
                        );
                    };
                };
            },
            true
        );
        String value = "$" + "{=hits}";
        var plan = new ActionCompiler(List.of(print))
            .compile(
                List.of(
                    "<set-variable name=hits value='hits + 1'>",
                    "<print at=50ms>Prepared: " + value,
                    "print: Current: " + value,
                    "join:",
                    "<stop if='hits == 2'>"
                ),
                compilation
            );
        try (var io = TaskExecutor.io("demo", TaskLimits.of(2, 8));
            var runtime = new ActionRuntime(
                io,
                NamespacedKey.parse("demo:actions"),
                expressions,
                4,
                Duration.ofSeconds(2)
            )) {
            var detached = new ActionContext(
                Optional.empty(),
                Map.of("hits", Expression.Value.of(BigDecimal.ONE)),
                Map.of()
            );
            var outcome = runtime.execute(plan, detached)
                .result()
                .toCompletableFuture()
                .get(2, TimeUnit.SECONDS);
            if (outcome.state() != ActionExecution.State.STOPPED) {
                throw new AssertionError(outcome);
            }
            System.out.println(outcome.state());
        }
    }
}
