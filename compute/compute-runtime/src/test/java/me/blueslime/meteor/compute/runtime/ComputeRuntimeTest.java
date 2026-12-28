package me.blueslime.meteor.compute.runtime;

import me.blueslime.meteor.compute.api.*;
import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import me.blueslime.meteor.core.concurrency.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.jupiter.api.Assertions.*;

class ComputeRuntimeTest {
    private static final TerrainBatch BATCH = new TerrainBatch(new TerrainSpec(0, 1, -1, 1), new int[] { 0, 0 });

    @Test
    void fallbackIsExplicitAndReferenceIsDeterministic() throws Exception {
        var closed = new AtomicBoolean();
        TerrainComputer optional = new TerrainComputer() {
            public String name() {
                return "optional";
            }

            public TerrainResult sample(TerrainBatch batch) {
                throw new ComputeUnavailableException("not available");
            }

            @Override
            public void close() {
                closed.set(true);
            }
        };
        try (var runtime = new ComputeRuntime(TaskLimits.of(1, 2), Optional.of(optional))) {
            var value = runtime.sample(BATCH).await(Duration.ofSeconds(3)).orThrow();
            assertTrue(value.fallback());
            assertEquals("java-terrain-v1", value.engine());
            assertArrayEquals(
                new JavaTerrainComputer().sample(BATCH).heights(),
                value.result().heights()
            );
        }
        assertTrue(closed.get());
    }

    @Test
    void refusesUnboundedAndDoesNotHideProgrammingErrors() throws Exception {
        assertThrows(
            IllegalArgumentException.class,
            () -> new ComputeRuntime(TaskLimits.of(1, 257))
        );
        TerrainComputer invalid = new TerrainComputer() {
            public String name() {
                return "invalid";
            }

            public TerrainResult sample(TerrainBatch batch) {
                throw new IllegalArgumentException("bug");
            }
        };
        try (var runtime = new ComputeRuntime(TaskLimits.of(1, 2), Optional.of(invalid))) {
            var result = runtime.sample(BATCH).await(Duration.ofSeconds(3));
            assertInstanceOf(TaskResult.Failure.class, result);
        }
    }

    @Test
    void cancellationRetainsCapacityUntilPhysicalRetirement() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TerrainComputer held = new TerrainComputer() {
            public String name() {
                return "held";
            }

            public TerrainResult sample(TerrainBatch batch) {
                started.countDown();
                while (true) {
                    try {
                        release.await();
                        break;
                    } catch (InterruptedException ignored) {}
                }
                return new JavaTerrainComputer().sample(batch);
            }
        };
        try (var runtime = new ComputeRuntime(TaskLimits.of(1, 1), Optional.of(held))) {
            var task = runtime.sample(BATCH);
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                assertTrue(task.cancel());
                assertThrows(RejectedExecutionException.class, () -> runtime.sample(BATCH));
            } finally {
                release.countDown();
            }
            assertInstanceOf(TaskResult.Cancelled.class, task.await(Duration.ofSeconds(3)));
            assertEquals(
                "held",
                runtime.sample(BATCH).await(Duration.ofSeconds(3)).orThrow().engine()
            );
        }
    }
}
