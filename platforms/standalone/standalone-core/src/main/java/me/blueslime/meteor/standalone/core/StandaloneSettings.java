package me.blueslime.meteor.standalone.core;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.configuration.runtime.ConfigurationHandle;
import me.blueslime.meteor.configuration.yaml.YamlFiles;
import me.blueslime.meteor.serialization.api.Codecs;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.core.time.TimerLimits;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;

/** Immutable bootstrap settings: changing pool sizes on disk requires a new host activation. */
public record StandaloneSettings(
    TaskLimits io,
    TaskLimits cpu,
    SchedulerLimits scheduler,
    TimerLimits timers,
    Duration shutdownTimeout
) {
    public StandaloneSettings {
        Objects.requireNonNull(io);
        Objects.requireNonNull(cpu);
        Objects.requireNonNull(scheduler);
        Objects.requireNonNull(timers);
        Objects.requireNonNull(shutdownTimeout);
        if (shutdownTimeout.isNegative() || shutdownTimeout.isZero()) {
            throw new IllegalArgumentException("Positive shutdown timeout required");
        }
        shutdownTimeout.toNanos();
    }

    private static ConfigKey<Integer> bounded(String key, int fallback, int min, int max) {
        return ConfigKey.defaulted(key, Codecs.INT, fallback)
            .check(n -> n >= min && n <= max, "Expected " + min + ".." + max);
    }

    private static final ConfigKey<Integer> IO = bounded("runtime.io.parallelism", 16, 1, 4096);
    private static final ConfigKey<Integer> IO_MAX = bounded("runtime.io.max-outstanding", 256, 1, 65536);
    private static final ConfigKey<Integer> CPU = bounded(
        "runtime.cpu.parallelism",
        Math.max(1, Math.min(8, Runtime.getRuntime().availableProcessors())),
        1,
        256
    );
    private static final ConfigKey<Integer> CPU_MAX = bounded("runtime.cpu.max-outstanding", 64, 1, 65536);
    private static final ConfigKey<Integer> SCHED = bounded("runtime.scheduler.max-outstanding", 256, 1, 65536);
    private static final ConfigKey<Integer> SCOPE = bounded("runtime.scheduler.max-per-scope", 64, 1, 65536);
    private static final ConfigKey<Integer> TIMER = bounded("runtime.timers.max-scheduled", 256, 1, 65536);
    private static final ConfigKey<Integer> STOP = bounded("runtime.shutdown-timeout-ms", 5000, 10, 120000);
    public static final ConfigurationDefinition<StandaloneSettings> DEFINITION = new ConfigurationDefinition<>(
        ConfigurationSchema.of(IO, IO_MAX, CPU, CPU_MAX, SCHED, SCOPE, TIMER, STOP),
        values -> {
            var timeout = Duration.ofMillis(values.get(STOP));
            return new StandaloneSettings(
                new TaskLimits(values.get(IO), values.get(IO_MAX), timeout),
                new TaskLimits(values.get(CPU), values.get(CPU_MAX), timeout),
                new SchedulerLimits(values.get(SCHED), values.get(SCOPE), timeout),
                new TimerLimits(values.get(TIMER), timeout),
                timeout
            );
        }
    );

    public static StandaloneSettings defaults() {
        return DEFINITION.compile(
            DEFINITION
                .schema()
                .validate(me.blueslime.meteor.serialization.api.DataValue.object())
        );
    }

    public static ConfigurationSnapshot<StandaloneSettings> load(Path file) {
        try (var handle = new ConfigurationHandle<>(
            NamespacedKey.parse("meteor:standalone-bootstrap"),
            YamlFiles.source(file),
            DEFINITION
        )) {
            var result = handle.initialize();
            if (!result.successful()) {
                throw new IllegalArgumentException(
                    "Invalid standalone configuration: " + result.issues()
                );
            }
            return handle.snapshot();
        }
    }
}
