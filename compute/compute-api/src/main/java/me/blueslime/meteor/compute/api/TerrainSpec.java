package me.blueslime.meteor.compute.api;

/** Integer value-noise parameters. Version 1 is deterministic across Java and native engines. */
public record TerrainSpec(
    long seed,
    int cellSize,
    int minHeight,
    int maxHeight
) {
    public static final int ABI_VERSION = 1;

    public TerrainSpec {
        if (cellSize < 1 || cellSize > 4096 || Integer.bitCount(cellSize) != 1) {
            throw new IllegalArgumentException("cellSize must be a power of two in [1,4096]");
        }
        if (minHeight < -1_000_000 || maxHeight > 1_000_000 || minHeight > maxHeight) {
            throw new IllegalArgumentException("Invalid terrain height interval");
        }
    }
}
