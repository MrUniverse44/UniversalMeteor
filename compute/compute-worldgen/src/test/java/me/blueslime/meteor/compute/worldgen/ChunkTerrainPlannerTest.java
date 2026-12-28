package me.blueslime.meteor.compute.worldgen;

import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ChunkTerrainPlannerTest {
    private final WorldBounds bounds = new WorldBounds(-64, 320);

    @Test
    void deterministicChunksNegativeCoordinatesAndBiomeColumns() {
        var a = new ChunkTerrainPlanner(
            new JavaTerrainComputer(),
            WorldTerrainProfile.overworld(),
            2
        );
        var b = new ChunkTerrainPlanner(
            new JavaTerrainComputer(),
            WorldTerrainProfile.overworld(),
            0
        );
        var plan = a.plan(789, -2, 1, bounds);
        assertArrayEquals(plan.surfaces(), b.plan(789, -2, 1, bounds).surfaces());
        assertEquals(plan.column(15, 0), a.column(789, -17, 16, bounds));
        var copy = plan.surfaces();
        copy[0] = 99999;
        assertNotEquals(99999, plan.surface(0, 0));
        for (int x = 0; x < 16; x++) {
            for (int z = 0; z < 16; z++) {
                var c = plan.column(x, z);
                assertEquals(c.stoneTo(), c.soilFrom());
                assertEquals(c.soilTo(), c.topY());
                assertTrue(c.waterFrom() <= c.waterTo());
                assertTrue(c.firstAir(true) <= bounds.maxY());
            }
        }
        assertThrows(IllegalArgumentException.class, () -> a.plan(1, 0, 0, new WorldBounds(0, 20)));
        assertThrows(ArithmeticException.class, () -> a.plan(1, Integer.MAX_VALUE, 0, bounds));
    }

    @Test
    void concurrentCacheRemainsBoundedAndPlanIsDeterministic() throws Exception {
        var a = new ChunkTerrainPlanner(
            new JavaTerrainComputer(),
            WorldTerrainProfile.overworld(),
            4
        );
        try (var workers = Executors.newFixedThreadPool(8)) {
            var futures = new ArrayList<Future<ChunkTerrain>>();
            for (int i = 0; i < 100; i++) {
                int x = i % 8;
                futures.add(workers.submit(() -> a.plan(3, x, -4, bounds)));
            }
            for (int i = 0; i < futures.size(); i++) {
                assertArrayEquals(
                    a.plan(3, i % 8, -4, bounds).surfaces(),
                    futures.get(i).get(5, TimeUnit.SECONDS).surfaces()
                );
            }
            assertTrue(a.cachedChunks() <= 4);
            a.clear();
            assertEquals(0, a.cachedChunks());
        }
    }
}
