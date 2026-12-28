package me.blueslime.meteor.compute.worldgen;

import me.blueslime.meteor.compute.ffm.RustTerrainComputer;
import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "meteor.compute.native.path", matches = ".+")
class ChunkWorldgenRustParityTest {
    @Test
    void nativeAndJavaMultiOctaveChunkPlansAgree() {
        var loaded = RustTerrainComputer.tryLoad(
            Path.of(System.getProperty("meteor.compute.native.path")),
            System.getProperty("meteor.compute.native.sha256")
        );
        try (var rust = loaded.engine().orElseThrow(() -> new AssertionError(loaded.detail()));
            var reference = new JavaTerrainComputer()) {
            var a = new ChunkTerrainPlanner(reference, WorldTerrainProfile.overworld(), 16);
            var b = new ChunkTerrainPlanner(rust, WorldTerrainProfile.overworld(), 16);
            var limits = new WorldBounds(-64, 320);
            for (long seed : new long[] { 0, -1, 817, Long.MIN_VALUE, Long.MAX_VALUE }) {
                for (int x = -3; x <= 3; x++) {
                    for (int z = -2; z <= 2; z++) {
                        var left = a.plan(seed, x, z, limits);
                        var right = b.plan(seed, x, z, limits);
                        assertArrayEquals(
                            left.surfaces(),
                            right.surfaces(),
                            seed + " " + x + " " + z
                        );
                        for (int local = 0; local < 16; local++) {
                            assertEquals(left.column(local, local), right.column(local, local));
                        }
                    }
                }
            }
        }
    }
}
