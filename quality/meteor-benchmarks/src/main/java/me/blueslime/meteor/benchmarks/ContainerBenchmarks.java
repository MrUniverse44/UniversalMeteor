package me.blueslime.meteor.benchmarks;

import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.implementation.data.Implement;
import org.openjdk.jmh.annotations.*;

import java.util.concurrent.TimeUnit;

/** Compile separately from consumers. No dependency on JMH is introduced into the runtime. */
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(2)
public class ContainerBenchmarks {
    static final ServiceKey<String> HOT = ServiceKey.of(String.class, "entry-0");

    public static final class Injected {
        final String value;

        public Injected(@Implement(identifier = "entry-0") String value) {
            this.value = value;
        }
    }

    private static ServiceContainer populated(int count) {
        var container = new ServiceContainer();
        for (int i = 0; i < count; i++) {
            container.register(ServiceKey.of(String.class, "entry-" + i), "warm");
        }
        container.register(Integer.class, 42);
        return container;
    }

    @State(Scope.Thread)
    public static class Registry {
        @Param({ "16", "256", "4096" })
        public int registered;

        ServiceContainer container;

        @Setup(Level.Trial)
        public void setup() {
            container = populated(registered);
        }

        @TearDown(Level.Trial)
        public void close() {
            container.close();
        }
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public String requireKey(Registry state) {
        return state.container.require(HOT);
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public String fetchNamed(Registry state) {
        return state.container.fetch(String.class, "entry-0");
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public Integer fetchUnnamed(Registry state) {
        return state.container.fetch(Integer.class);
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public Injected construct(Registry state) {
        return state.container.create(Injected.class);
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public Object replace(Registry state) {
        return state.container.replace(HOT, "changed");
    }

    @Benchmark
    @BenchmarkMode(Mode.AverageTime)
    @OutputTimeUnit(TimeUnit.NANOSECONDS)
    public Object replaceAndSnapshot(Registry state) {
        state.container.replace(HOT, "changed");
        return state.container.snapshot();
    }

    @State(Scope.Group)
    public static class SharedRegistry {
        @Param({ "256", "4096" })
        public int registered;

        ServiceContainer container;

        @Setup(Level.Trial)
        public void setup() {
            container = populated(registered);
        }

        @TearDown(Level.Trial)
        public void close() {
            container.close();
        }
    }

    @Benchmark
    @Group("readWrite")
    @GroupThreads(3)
    @BenchmarkMode(Mode.Throughput)
    @OutputTimeUnit(TimeUnit.SECONDS)
    public String read(SharedRegistry state) {
        return state.container.require(HOT);
    }

    @Benchmark
    @Group("readWrite")
    @GroupThreads(1)
    @BenchmarkMode(Mode.Throughput)
    @OutputTimeUnit(TimeUnit.SECONDS)
    public Object write(SharedRegistry state) {
        return state.container.replace(HOT, "changed");
    }
}
