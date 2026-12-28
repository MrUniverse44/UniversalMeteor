package me.blueslime.meteor.actions.compiler;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ActionCompilerTest {
    private final String slot = "$" + "{";

    private ActionCompiler.Compilation context() {
        return new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of("points", Type.NUMBER)),
            Set.of("player_name"),
            (id, c) -> Optional.of("§x-not-format"),
            ExpressionRuntime.standard()
        );
    }

    @Test
    void parsesLegacyAndQuotedAttributes() {
        var p = new ActionParser();
        assertEquals("say hi: later", p.parse("MSG: say hi: later").payload());
        var node = p.parse("<set-temp-variable name='points' value=\"2 + 3\" if='points > 0'>");
        assertEquals("2 + 3", node.attributes().get("value"));
        assertEquals("points > 0", node.required("if"));
        assertThrows(IllegalArgumentException.class, () -> p.parse("[msg a=1 a=2] x"));
        assertThrows(IllegalArgumentException.class, () -> p.parse("<msg a='bad> x"));
    }

    @Test
    void compilesTypedContextAndGuards() throws Exception {
        var compiler = new ActionCompiler(List.of());
        var ctx = context();
        var plan = compiler.compile(
            List.of(
                "<set-temp-variable name=points value='points + 2'>",
                "<noop at='5t' if='points == 3'>",
                "stop:"
            ),
            ctx
        );
        assertEquals(3, plan.steps().size());
        assertInstanceOf(ActionPlan.At.class, plan.steps().get(1).timing());
        var c = ActionContext.player(UUID.randomUUID(), Map.of("points", Value.of(BigDecimal.ONE)));
        plan.steps().getFirst().instruction().prepare(c).execute().toCompletableFuture().join();
        assertEquals("3", c.variables().get("points").display());
        assertEquals("3", ctx.text(slot + "points}").apply(c).plain());
        var text = ctx.text("&a" + slot + "player_name}").apply(c);
        assertEquals("§x-not-format", text.plain());
        assertEquals(0x55FF55, text.spans().getFirst().style().rgb());
        assertThrows(
            IllegalArgumentException.class,
            () -> compiler.compile(List.of("<noop if='points'>"), ctx)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> compiler.compile(List.of("<noop at=1s after=2s>"), ctx)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> compiler.compile(List.of("<noop typo=1>"), ctx)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> compiler.compile(List.of("unknown: x"), ctx)
        );
    }

    @Test
    void factoriesExplicitAndPreparedOnlyForAbsoluteUnguarded() {
        var action = new ActionCompiler.Definition(
            "visual",
            Set.of("v"),
            (n, c) -> x -> () -> CompletableFuture.completedFuture(
                ActionInstruction.Result.CONTINUE
            ),
            true
        );
        var compiler = new ActionCompiler(List.of(action));
        var plan = compiler.compile(
            List.of("<v at=10ms>", "<v at=20ms if='points > 0'>", "<v after=1s>"),
            context()
        );
        assertTrue(plan.steps().get(0).prepareAtScheduling());
        assertFalse(plan.steps().get(1).prepareAtScheduling());
        assertFalse(plan.steps().get(2).prepareAtScheduling());
        assertThrows(
            IllegalArgumentException.class,
            () -> new ActionCompiler(List.of(action, action))
        );
    }

    @Test
    void scriptsRepeatIncludesAndDiagnostics(
        @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir
    ) throws Exception {
        var c = new ActionCompiler(List.of());
        var nested = dir.resolve("parts.actions");
        java.nio.file.Files.writeString(
            nested,
            "# comment\n<repeat variable=i count=2 start=1>\n<set-variable name=points value=@{i}>\n<end-repeat>\n"
        );
        var entry = dir.resolve("main.actions");
        java.nio.file.Files.writeString(entry, "# header\n@include parts.actions\n\njoin:");
        var plan = c.compile(entry, context());
        assertEquals(3, plan.steps().size());
        assertInstanceOf(ActionPlan.Barrier.class, plan.steps().getLast().timing());
        assertEquals(2, c.compileInline("noop: && <stop>", context()).steps().size());
        assertEquals(
            java.time.Duration.ofNanos(250_000_000),
            ActionCompiler.parseDuration("0.25 sec")
        );
        assertEquals(java.time.Duration.ofNanos(250), ActionCompiler.parseDuration("0.25us"));
        java.nio.file.Files.writeString(nested, "@include main.actions");
        assertThrows(ActionCompileException.class, () -> c.compile(entry, context()));
        java.nio.file.Files.writeString(entry, "@include ../escape.actions");
        assertThrows(ActionCompileException.class, () -> c.compile(entry, context()));
        var invalid = assertThrows(
            ActionCompileException.class,
            () -> c.compile(List.of("# comment", "<noop unknown=1>"), context())
        );
        assertEquals(2, invalid.source().line());
        assertThrows(
            ActionCompileException.class,
            () -> c.compile(
                List.of(
                    "<repeat count=128>",
                    "<repeat var=j count=128>",
                    "<repeat var=k count=128>",
                    "<end-repeat>",
                    "<end-repeat>",
                    "<end-repeat>"
                ),
                context()
            )
        );
    }
}
