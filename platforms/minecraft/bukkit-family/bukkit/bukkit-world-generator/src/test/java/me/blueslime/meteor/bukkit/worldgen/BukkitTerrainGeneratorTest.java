package me.blueslime.meteor.bukkit.worldgen;

import org.bukkit.HeightMap;
import org.bukkit.generator.ChunkGenerator;
import org.bukkit.generator.WorldInfo;
import org.junit.jupiter.api.Test;
import java.util.Random;
import static org.junit.jupiter.api.Assertions.*;

/** API linkage check, no fake Bukkit server/registry. Geometry is tested in ChunkPainterTest. */
class BukkitTerrainGeneratorTest {
    @Test
    void adapterExposesNativeGenerationAndHeightmapCallbacks() throws Exception {
        assertTrue(ChunkGenerator.class.isAssignableFrom(BukkitTerrainGenerator.class));
        assertEquals(
            void.class,
            BukkitTerrainGenerator.class
                .getMethod(
                    "generateNoise",
                    WorldInfo.class,
                    Random.class,
                    int.class,
                    int.class,
                    ChunkGenerator.ChunkData.class
                )
                .getReturnType()
        );
        assertEquals(
            int.class,
            BukkitTerrainGenerator.class
                .getMethod(
                    "getBaseHeight",
                    WorldInfo.class,
                    Random.class,
                    int.class,
                    int.class,
                    HeightMap.class
                )
                .getReturnType()
        );
    }
}
