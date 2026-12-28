package me.blueslime.meteor.compute.ffm;

import me.blueslime.meteor.compute.api.*;
import me.blueslime.meteor.compute.java.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.*;
import java.util.Random;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "meteor.compute.native.path", matches = ".+")
class RustParityTest {
    private static Path library() {
        return Path.of(System.getProperty("meteor.compute.native.path"));
    }

    private static String trustedDigest() {
        return System.getProperty("meteor.compute.native.sha256");
    }

    @Test
    void rejectsDigestAndMatchesJavaAcrossBounds() throws Exception {
        assertTrue(RustTerrainComputer.tryLoad(library(), "0".repeat(64)).engine().isEmpty());
        var load = RustTerrainComputer.tryLoad(library(), trustedDigest());
        assertTrue(load.engine().isPresent(), load.detail());
        var nativeEngine = load.engine().orElseThrow();
        try (nativeEngine) {
            var javaEngine = new JavaTerrainComputer();
            var random = new Random(918273);
            int[] coords = new int[TerrainBatch.MAX_POINTS * 2];
            for (int i = 0; i < coords.length; i++) {
                coords[i] = random.nextInt();
            }
            coords[0] = Integer.MIN_VALUE;
            coords[1] = Integer.MAX_VALUE;
            coords[2] = -1;
            coords[3] = -1;
            for (int cell : new int[] { 1, 4, 16, 4096 }) {
                for (long seed : new long[] { 0, -1, Long.MIN_VALUE, random.nextLong() }) {
                    var batch = new TerrainBatch(
                        new TerrainSpec(seed, cell, -1_000_000, 1_000_000),
                        coords
                    );
                    assertArrayEquals(
                        javaEngine.sample(batch).heights(),
                        nativeEngine.sample(batch).heights(),
                        "cell=" + cell + ", seed=" + seed
                    );
                }
            }
            var empty = new TerrainBatch(new TerrainSpec(0, 1, 0, 0), new int[0]);
            assertEquals(0, nativeEngine.sample(empty).size());
        }
        assertThrows(
            ComputeUnavailableException.class,
            () -> nativeEngine.sample(
                new TerrainBatch(new TerrainSpec(0, 1, 0, 0), new int[0])
            )
        );
    }

    @Test
    void concurrentCallsKeepIndependentArena() throws Exception {
        var load = RustTerrainComputer.tryLoad(library(), trustedDigest());
        assertTrue(load.engine().isPresent(), load.detail());
        try (var nativeEngine = load.engine().orElseThrow();
            var pool = Executors.newFixedThreadPool(4)) {
            var tasks = new java.util.ArrayList<Callable<Void>>();
            for (int i = 0; i < 16; i++) {
                int seed = i;
                tasks.add(
                    () -> {
                        var batch = TerrainBatch.rectangle(
                            new TerrainSpec(seed, 16, -64, 319),
                            -100,
                            100,
                            32,
                            32
                        );
                        assertArrayEquals(
                            new JavaTerrainComputer().sample(batch).heights(),
                            nativeEngine.sample(batch).heights()
                        );
                        return null;
                    }
                );
            }
            for (var result : pool.invokeAll(tasks)) {
                result.get(3, TimeUnit.SECONDS);
            }
        }
    }
}
