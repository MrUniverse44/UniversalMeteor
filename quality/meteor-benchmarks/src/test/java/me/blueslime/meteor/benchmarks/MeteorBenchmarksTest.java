package me.blueslime.meteor.benchmarks;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MeteorBenchmarksTest {
    @Test
    void allOperationsAreExecutable() throws Exception {
        var bench = new MeteorBenchmarks();
        bench.setup();
        try {
            assertNotNull(bench.expressionCompile());
            assertEquals(
                "128",
                ((me.blueslime.meteor.expressions.api.Expression.Value) bench.expressionCompileAndEvaluate())
                    .display()
            );
            assertEquals(bench.expressionCompileAndEvaluate(), bench.expressionEvaluatePrepared());
            assertNotNull(bench.textCompile());
            assertEquals(
                "Meteor | 42 online",
                ((me.blueslime.meteor.text.api.Text) bench.preparedTextRender()).plain()
            );
            assertEquals(new MeteorBenchmarks.Account("bench", 42), bench.storageRoundTrip());
            assertNotNull(bench.cachedStatusSelect());
        } finally {
            bench.close();
        }
    }
}
