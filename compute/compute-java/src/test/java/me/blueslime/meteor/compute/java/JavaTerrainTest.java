package me.blueslime.meteor.compute.java;

import me.blueslime.meteor.compute.api.*;
import org.junit.jupiter.api.Test;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class JavaTerrainTest {
    @Test
    void deterministicAndChunkIndependent() {
        var spec = new TerrainSpec(42, 16, -64, 319);
        var engine = new JavaTerrainComputer();
        var a = engine.sample(TerrainBatch.rectangle(spec, -16, -16, 32, 32));
        var b = engine.sample(new TerrainBatch(spec, new int[] { -1, -1, 0, 0, 15, 15 }));
        assertArrayEquals(
            new int[] { a.height(15 * 32 + 15), a.height(16 * 32 + 16), a.height(31 * 32 + 31) },
            b.heights()
        );
        assertArrayEquals(a.heights(), engine.sample(a.batch()).heights());
        assertNotEquals(a.height(0), a.height(1023));
    }

    @Test
    void versionOneGoldenVectors() {
        // Calculated independently from unsigned 64-bit lattice integer arithmetic.
        var batch = new TerrainBatch(
            new TerrainSpec(42, 16, -64, 319),
            new int[] {
                -17,
                -16,
                -1,
                -1,
                0,
                0,
                1,
                1,
                16,
                16,
                Integer.MIN_VALUE,
                Integer.MAX_VALUE
            }
        );
        assertArrayEquals(
            new int[] { 253, 207, 226, 224, 269, 182 },
            new JavaTerrainComputer().sample(batch).heights()
        );
    }

    @Test
    void supportsExtremaAndSingleHeight() {
        var engine = new JavaTerrainComputer();
        for (int cell : new int[] { 1, 16, 4096 }) {
            var batch = new TerrainBatch(
                new TerrainSpec(Long.MIN_VALUE, cell, -1_000_000, 1_000_000),
                new int[] {
                    Integer.MIN_VALUE,
                    Integer.MAX_VALUE,
                    Integer.MAX_VALUE,
                    Integer.MIN_VALUE
                }
            );
            for (int h : engine.sample(batch).heights()) {
                assertTrue(h >= -1_000_000 && h <= 1_000_000);
            }
        }
        assertArrayEquals(
            new int[] { -1, -1 },
            engine.sample(
                new TerrainBatch(
                    new TerrainSpec(-1, 16, -1, -1),
                    new int[] { -5, 8, 1, 2 }
                )
            )
                .heights()
        );
        assertEquals(
            0,
            engine.sample(new TerrainBatch(new TerrainSpec(0, 1, 0, 0), new int[0])).size()
        );
    }

    @Test
    void usesStandardSha256() {
        byte[] data = "abc".getBytes(StandardCharsets.UTF_8);
        String expected = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
        assertEquals(expected, Integrity.sha256Hex(data));
        assertTrue(Integrity.matchesSha256(data, expected));
        assertFalse(Integrity.matchesSha256(new byte[0], expected));
        assertThrows(
            IllegalArgumentException.class,
            () -> Integrity.matchesSha256(data, "invalid")
        );
    }
}
