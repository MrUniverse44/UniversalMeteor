package me.blueslime.meteor.expressions.runtime;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.*;
import me.blueslime.meteor.expressions.compiler.ExpressionCompiler;
import java.util.*;
import java.math.*;

class ExpressionsTest {
    final ExpressionCompiler compiler = new ExpressionCompiler();
    final ExpressionRuntime runtime = ExpressionRuntime.standard();
    final ExpressionSchema schema = ExpressionSchema.standard(Map.of("count", Type.NUMBER));

    Value eval(String s) {
        return runtime.evaluate(
            compiler.compile(s, schema),
            Map.of("count", Value.of(BigDecimal.TEN))
        );
    }

    @Test
    void precedence() {
        assertEquals("16", eval("count + 2 * 3").display());
        assertTrue(eval("count >= 10 && min(3,5)==3").bool());
    }

    @Test
    void shortCircuit() {
        assertFalse(eval("false && (1/0==0)").bool());
        assertTrue(eval("true || (1/0==0)").bool());
    }

    @Test
    void strings() {
        assertEquals("hello!", eval("lower(\"HELLO\")+\"!\"").string());
        assertEquals("1", eval("len(\"😀\")").display());
    }

    @Test
    void typing() {
        assertThrows(ExpressionException.class, () -> compiler.compile("count + true", schema));
        assertThrows(
            ExpressionException.class,
            () -> compiler.compile("system(\"whoami\")", schema)
        );
        assertThrows(ExpressionException.class, () -> compiler.compile("unknown", schema));
    }

    @Test
    void limits() {
        assertThrows(
            ExpressionException.class,
            () -> compiler.compile("(".repeat(60) + "1" + ")".repeat(60), schema)
        );
        assertThrows(
            ExpressionException.class,
            () -> compiler.compile("1+".repeat(300) + "1", schema)
        );
    }

    @Test
    void geometryAndStringPredicates() {
        assertEquals(1, eval("sin(rad(90))").number().doubleValue(), 1e-10);
        assertEquals(8, eval("pow(2,3)").number().doubleValue(), 1e-10);
        assertEquals(10, eval("clamp(30,0,10)").number().doubleValue(), 1e-10);
        assertEquals(2.5, eval("lerp(0,10,0.25)").number().doubleValue(), 1e-10);
        assertTrue(
            eval(
                "contains(\"Meteor\",\"teo\") && startsWith(\"Meteor\",\"Met\") && equalsIgnoreCase(\"PAPER\",\"paper\")"
            )
                .bool()
        );
        assertThrows(IllegalArgumentException.class, () -> eval("sqrt(-1)"));
    }

    @Test
    void numericEquality() {
        assertTrue(eval("1.00 == 1").bool());
        assertThrows(ArithmeticException.class, () -> eval("1 / 0"));
    }
}
