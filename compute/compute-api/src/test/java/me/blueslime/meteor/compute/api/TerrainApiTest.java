package me.blueslime.meteor.compute.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainApiTest {
    private final TerrainSpec spec = new TerrainSpec(42, 16, -64, 319);

    @Test
    void validatesBounds() {
        assertThrows(IllegalArgumentException.class, () -> new TerrainSpec(0, 3, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TerrainSpec(0, 8192, -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TerrainSpec(0, 16, 10, 2));
        assertThrows(IllegalArgumentException.class, () -> new TerrainBatch(spec, new int[3]));
        assertThrows(
            IllegalArgumentException.class,
            () -> new TerrainBatch(spec, new int[(TerrainBatch.MAX_POINTS + 1) * 2])
        );
        assertThrows(
            ArithmeticException.class,
            () -> TerrainBatch.rectangle(spec, Integer.MAX_VALUE, 0, 2, 1)
        );
        assertThrows(
            IndexOutOfBoundsException.class,
            () -> new TerrainBatch(spec, new int[0]).x(-1)
        );
    }

    @Test
    void detachedAndOrdered() {
        int[] input = { -1, -2, 3, 4 };
        var batch = new TerrainBatch(spec, input);
        input[0] = 100;
        batch.coordinates()[1] = 100;
        assertEquals(-1, batch.x(0));
        assertEquals(-2, batch.z(0));
        var rect = TerrainBatch.rectangle(spec, -1, 2, 2, 2);
        assertArrayEquals(new int[] { -1, 2, 0, 2, -1, 3, 0, 3 }, rect.coordinates());
        int[] values = { 0, 100 };
        var result = new TerrainResult(batch, values);
        values[0] = -50;
        result.heights()[1] = 4096;
        assertArrayEquals(new int[] { 0, 100 }, result.heights());
        assertThrows(
            IllegalArgumentException.class,
            () -> new TerrainResult(batch, new int[] { 1, 320 })
        );
        assertThrows(IllegalArgumentException.class, () -> new TerrainResult(batch, new int[] { 1 }));
    }
}
