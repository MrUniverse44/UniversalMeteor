package me.blueslime.meteor.bukkit.worlds;

import java.util.*;

/**
 * Explicit, small, single-chunk conditional patch, not a block generator. Palette excludes fluids,
 * physics blocks and tile entities.
 */
public record ChunkPatch(
    ChunkRef chunk,
    List<Change> changes
) {
    public static final int LIMIT = 64;

    public enum Material {
        AIR,
        STONE,
        DIRT,
        GRASS_BLOCK,
        COBBLESTONE,
        DEEPSLATE
    }

    public record Position(
        int localX,
        int y,
        int localZ
    ) {
        public Position {
            Objects.checkIndex(localX, 16);
            Objects.checkIndex(localZ, 16);
        }
    }

    public record Change(
        Position position,
        Material expected,
        Material replacement
    ) {
        public Change {
            Objects.requireNonNull(position);
            Objects.requireNonNull(expected);
            Objects.requireNonNull(replacement);
            if (expected == replacement) {
                throw new IllegalArgumentException("No-op change");
            }
        }
    }

    public ChunkPatch {
        Objects.requireNonNull(chunk);
        Objects.requireNonNull(changes);
        if (changes.isEmpty() || changes.size() > LIMIT) {
            throw new IllegalArgumentException("Patch change count must be 1..64");
        }
        changes = List.copyOf(changes);
        var positions = new HashSet<Position>();
        for (Change change : changes) {
            if (!positions.add(change.position())) {
                throw new IllegalArgumentException("Duplicate block position");
            }
        }
    }
}
