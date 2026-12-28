package me.blueslime.meteor.benchmarks;

import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.StatusRouter;
import me.blueslime.meteor.text.api.Text;
import org.openjdk.jmh.annotations.*;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Hosts/rules benchmark, no actual network or server IO. Sample mode reports percentiles. */
@BenchmarkMode({ Mode.AverageTime, Mode.SampleTime })
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@State(Scope.Benchmark)
public class StatusSelectionBenchmark {
    @Param({ "1", "10", "100" })
    public int profiles;

    @Param({ "MATCH", "MISS" })
    public String scenario;

    private StatusRouter<String> router;
    private StatusRequest request;

    @Setup
    public void setup() throws Exception {
        router = new StatusRouter<>(s -> s.description().plain(), () -> 0L);
        var rules = new ArrayList<StatusRules.Rule>();
        for (int i = 0; i < profiles; i++) {
            rules.add(
                new StatusRules.Rule(
                    "p" + i,
                    profiles - i,
                    new StatusRules.Match(
                        Optional.of("host-" + i + ".example.test"),
                        OptionalInt.empty(),
                        Optional.empty()
                    ),
                    snapshot("Profile " + i)
                )
            );
        }
        router.replace(
            new StatusRules(rules, snapshot("fallback"), Duration.ofSeconds(5), Duration.ZERO)
        );
        request = new StatusRequest(
            scenario.equals("MATCH")
                ? "host-" + (profiles - 1) + ".example.test"
                : "unknown.example.test",
            OptionalInt.of(767),
            Optional.empty()
        );
    }

    private static StatusSnapshot snapshot(String text) {
        return new StatusSnapshot(
            Text.plain(text),
            new StatusSnapshot.Version("Meteor", 767),
            Optional.empty(),
            Optional.empty()
        );
    }

    @Benchmark
    public Object select() {
        return router.select(request).orElseThrow();
    }

    @TearDown
    public void close() {
        router.close();
    }
}
