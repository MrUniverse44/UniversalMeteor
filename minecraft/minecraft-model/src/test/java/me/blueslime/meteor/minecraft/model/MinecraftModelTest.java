package me.blueslime.meteor.minecraft.model;

import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MinecraftModelTest {
    @Test
    void negativeCoordinatesFloorBeforeChunkConversion() {
        var world = new WorldId(NamespacedKey.parse("minecraft:overworld"));
        var loc = new MinecraftLocation(world, -0.1, 64, -16.1, 0, 0);
        assertEquals(new BlockPosition(world, -1, 64, -17), loc.block());
        assertEquals(new ChunkPosition(world, -1, -2), loc.block().chunk());
    }

    @Test
    void rejectsNonFiniteAndOverflow() {
        var world = new WorldId(NamespacedKey.parse("minecraft:overworld"));
        assertThrows(
            IllegalArgumentException.class,
            () -> new MinecraftLocation(world, Double.NaN, 0, 0, 0, 0)
        );
        assertThrows(
            ArithmeticException.class,
            () -> new MinecraftLocation(world, Double.MAX_VALUE, 0, 0, 0, 0).block()
        );
    }
}
