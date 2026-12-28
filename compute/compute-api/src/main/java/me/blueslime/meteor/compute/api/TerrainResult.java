package me.blueslime.meteor.compute.api;

import java.util.Objects;

/** Checked, detached response in the same coordinate order as the request. */
public final class TerrainResult {
    private final TerrainBatch batch;
    private final int[] heights;

    public TerrainResult(TerrainBatch batch, int[] heights) {
        this.batch = Objects.requireNonNull(batch);
        Objects.requireNonNull(heights);
        if (heights.length != batch.size()) {
            throw new IllegalArgumentException("Unexpected result length");
        }
        this.heights = heights.clone();
        for (int height : this.heights) {
            if (height < batch.spec().minHeight() || height > batch.spec().maxHeight()) {
                throw new IllegalArgumentException("Height outside requested range");
            }
        }
    }

    public TerrainBatch batch() {
        return batch;
    }

    public int size() {
        return heights.length;
    }

    public int height(int i) {
        return heights[i];
    }

    public int[] heights() {
        return heights.clone();
    }
}
