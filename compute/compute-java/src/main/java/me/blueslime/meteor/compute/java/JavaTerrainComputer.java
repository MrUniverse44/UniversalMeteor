package me.blueslime.meteor.compute.java;

import me.blueslime.meteor.compute.api.*;
import java.util.Objects;

/**
 * Reference algorithm: unsigned SplitMix finalizer lattice hash, integer bilinear interpolation.
 * All coordinates, including negative coordinates and signed int extrema, are defined.
 */
public final class JavaTerrainComputer implements TerrainComputer {
    @Override
    public String name() {
        return "java-terrain-v1";
    }

    @Override
    public TerrainResult sample(TerrainBatch batch) {
        Objects.requireNonNull(batch);
        int[] heights = new int[batch.size()];
        for (int i = 0; i < heights.length; i++) {
            heights[i] = height(batch.spec(), batch.x(i), batch.z(i));
        }
        return new TerrainResult(batch, heights);
    }

    public static int height(TerrainSpec spec, int x, int z) {
        long cell = spec.cellSize();
        long gx = Math.floorDiv((long) x, cell), gz = Math.floorDiv((long) z, cell);
        long fx = Math.floorMod((long) x, cell), fz = Math.floorMod((long) z, cell);
        long width = (long) spec.maxHeight() - spec.minHeight() + 1;
        long a = blend(
            lattice(spec.seed(), gx, gz, width),
            lattice(spec.seed(), gx + 1, gz, width),
            fx,
            cell
        );
        long b = blend(
            lattice(spec.seed(), gx, gz + 1, width),
            lattice(spec.seed(), gx + 1, gz + 1, width),
            fx,
            cell
        );
        return (int) (spec.minHeight() + blend(a, b, fz, cell));
    }

    private static long blend(long a, long b, long fraction, long cell) {
        return (a * (cell - fraction) + b * fraction) / cell;
    }

    private static long lattice(long seed, long x, long z, long width) {
        long v = seed ^ (x * 0x9E3779B97F4A7C15L) ^ (z * 0xD1B54A32D192ED03L);
        v = (v ^ (v >>> 30)) * 0xBF58476D1CE4E5B9L;
        v = (v ^ (v >>> 27)) * 0x94D049BB133111EBL;
        v ^= v >>> 31;
        return Long.remainderUnsigned(v, width);
    }
}
