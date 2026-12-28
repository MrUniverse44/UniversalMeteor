package me.blueslime.meteor.benchmarks;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.expressions.compiler.ExpressionCompiler;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.StatusRouter;
import me.blueslime.meteor.placeholders.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.StorageCodecs;
import me.blueslime.meteor.storage.codec.StorageCodec;
import me.blueslime.meteor.text.api.Text;
import me.blueslime.meteor.text.compiler.TextCompiler;
import org.openjdk.jmh.annotations.*;
import java.math.BigDecimal;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Separate cold compilation, prepared execution, typed round trip and cache-only ping. */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
@State(Scope.Thread)
public class MeteorBenchmarks {
    private final ExpressionCompiler expressionCompiler = new ExpressionCompiler();
    private final ExpressionRuntime runtime = ExpressionRuntime.standard();
    private final TextCompiler textCompiler = new TextCompiler();
    private final ExpressionSchema schema = ExpressionSchema.standard(Map.of("online", Expression.Type.NUMBER));
    private final Map<String, Expression.Value> variables = Map
        .of("online", Expression.Value.of(BigDecimal.valueOf(42)));
    private static final String EXPR = "online * 3 + 2";
    private static final String TEMPLATE = "&aMeteor &7| &f${= online} online";
    private final Expression preparedExpression = expressionCompiler.compile(EXPR, schema);
    private final TextCompiler.Template prepared = textCompiler.compile(TEMPLATE, schema, Set.of());
    private final PlaceholderLookup placeholders = (key, ctx) -> Optional.empty();
    private final StorageCodec<Account, String> codec;
    private final Account account = new Account("bench", 42);
    private final StatusRouter<String> router = new StatusRouter<>(s -> s.description().plain(), () -> 0);
    private final StatusRequest request = new StatusRequest("play.example.test", OptionalInt.of(767), Optional.empty());

    public record Account(
        String id,
        int balance
    ) {}

    public MeteorBenchmarks() {
        var id = StorageField.id(Codecs.STRING);
        var balance = StorageField.required("balance", Codecs.INT);
        codec = StorageCodecs.builder(
            Account.class,
            NamespacedKey.parse("bench:accounts"),
            1,
            id,
            Account::id,
            v -> new Account(v.get(id), v.get(balance))
        )
            .field(balance, Account::balance)
            .build();
    }

    @Setup
    public void setup() throws Exception {
        var status = new StatusSnapshot(
            Text.plain("Meteor"),
            new StatusSnapshot.Version("Meteor", 767),
            Optional.empty(),
            Optional.empty()
        );
        var match = new StatusRules.Match(
            Optional.of("play.example.test"),
            OptionalInt.empty(),
            Optional.empty()
        );
        router.replace(
            new StatusRules(
                List.of(new StatusRules.Rule("main", 1, match, status)),
                status,
                Duration.ofSeconds(10),
                Duration.ZERO
            )
        );
    }

    @TearDown
    public void close() {
        router.close();
    }

    @Benchmark
    public Object expressionCompile() {
        return expressionCompiler.compile(EXPR, schema);
    }

    @Benchmark
    public Object expressionCompileAndEvaluate() {
        return runtime.evaluate(expressionCompiler.compile(EXPR, schema), variables);
    }

    @Benchmark
    public Object expressionEvaluatePrepared() {
        return runtime.evaluate(preparedExpression, variables);
    }

    @Benchmark
    public Object textCompile() {
        return textCompiler.compile(TEMPLATE, schema, Set.of());
    }

    @Benchmark
    public Object preparedTextRender() {
        return prepared.render(placeholders, PlaceholderContext.empty(), runtime, variables);
    }

    @Benchmark
    public Object storageRoundTrip() {
        return codec.decode(codec.encode(account));
    }

    @Benchmark
    public Object cachedStatusSelect() {
        return router.select(request).orElseThrow();
    }
}
