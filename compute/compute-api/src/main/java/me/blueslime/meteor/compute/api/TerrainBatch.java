package me.blueslime.meteor.compute.api;

import java.util.Objects;

/**
 * Detached, immutable interleaved X,Z coordinates. No platform objects cross a compute boundary.
 */
public final class TerrainBatch {
    public static final int MAX_POINTS = 16_384;
    private final TerrainSpec spec;
    private final int[] xz;

    public TerrainBatch(TerrainSpec spec, int[] xz) {
        this.spec = Objects.requireNonNull(spec);
        Objects.requireNonNull(xz);
        if (xz.length % 2 != 0 || xz.length / 2 > MAX_POINTS) {
            throw new IllegalArgumentException("Expected bounded X,Z coordinate pairs");
        }
        this.xz = xz.clone();
    }

    /** Row-major: X advances first. Checks coordinate overflow before allocation. */
    public static TerrainBatch rectangle(TerrainSpec spec, int x, int z, int width, int depth) {
        if (width <= 0 || depth <= 0 || (long) width * depth > MAX_POINTS) {
            throw new IllegalArgumentException("Invalid batch dimensions");
        }
        Math.addExact(x, width - 1);
        Math.addExact(z, depth - 1);
        int[] points = new int[width * depth * 2];
        for (int row = 0, i = 0; row < depth; row++) {
            for (int col = 0; col < width; col++) {
                points[i++] = x + col;
                points[i++] = z + row;
            }
        }
        return new TerrainBatch(spec, points);
    }

    public TerrainSpec spec() {
        return spec;
    }

    public int size() {
        return xz.length / 2;
    }

    public int x(int i) {
        Objects.checkIndex(i, size());
        return xz[i * 2];
    }

    public int z(int i) {
        Objects.checkIndex(i, size());
        return xz[i * 2 + 1];
    }

    public int[] coordinates() {
        return xz.clone();
    }
}
