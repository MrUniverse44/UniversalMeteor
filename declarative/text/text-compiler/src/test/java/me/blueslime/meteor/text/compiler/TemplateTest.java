package me.blueslime.meteor.text.compiler;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.*;
import java.util.*;

class TemplateTest {
    @Test
    void expressionAndStyle() {
        var t = new TextCompiler()
            .compile(
                "&aOnline: ${= 1+2} ${= true && false} ${name}",
                ExpressionSchema.standard(Map.of()),
                Set.of("name")
            );
        var result = t.render(
            (id, c) -> Optional.of("&c<red>"),
            PlaceholderContext.empty(),
            ExpressionRuntime.standard(),
            Map.of()
        );
        assertEquals("Online: 3 false &c<red>", result.plain());
        assertTrue(
            result.spans().stream().allMatch(s -> Objects.equals(s.style().rgb(), 0x55FF55))
        );
    }

    @Test
    void invalid() {
        var c = new TextCompiler();
        assertThrows(
            IllegalArgumentException.class,
            () -> c.compile("${name", ExpressionSchema.standard(Map.of()), Set.of())
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> c.compile("${missing}", ExpressionSchema.standard(Map.of()), Set.of())
        );
    }
}
