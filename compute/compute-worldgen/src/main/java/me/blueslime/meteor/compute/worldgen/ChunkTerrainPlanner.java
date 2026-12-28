package me.blueslime.meteor.compute.worldgen;

import me.blueslime.meteor.compute.api.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Thread-safe generation plan. Engine is borrowed, never closed by planner. Cache reads are
 * lock-free. Write lock bounds retention and avoids unbounded memory during concurrent generation,
 * without holding it while computing.
 */
public final class ChunkTerrainPlanner {
    private record Key(
        long seed,
        int x,
        int z,
        WorldBounds bounds
    ) {}

    private final TerrainComputer engine;
    private final WorldTerrainProfile profile;
    private final int capacity;
    private final ConcurrentHashMap<Key, ChunkTerrain> cache = new ConcurrentHashMap<>();
    private final ArrayDeque<Key> fifo = new ArrayDeque<>();

    public ChunkTerrainPlanner(
        TerrainComputer engine,
        WorldTerrainProfile profile,
        int cachedChunks
    ) {
        this.engine = Objects.requireNonNull(engine);
        this.profile = Objects.requireNonNull(profile);
        if (cachedChunks < 0 || cachedChunks > 8192) {
            throw new IllegalArgumentException("Chunk cache limit");
        }
        capacity = cachedChunks;
    }

    public ChunkTerrain plan(long worldSeed, int chunkX, int chunkZ, WorldBounds bounds) {
        profile.verify(bounds);
        var key = new Key(worldSeed, chunkX, chunkZ, bounds);
        var cached = cache.get(key);
        if (cached != null) {
            return cached;
        }
        int x = Math.multiplyExact(chunkX, ChunkTerrain.EDGE),
            z = Math.multiplyExact(chunkZ, ChunkTerrain.EDGE);
        int[] surfaces = new int[ChunkTerrain.EDGE * ChunkTerrain.EDGE];
        Arrays.fill(surfaces, profile.baseHeight());
        for (var octave : profile.octaves()) {
            var spec = new TerrainSpec(
                worldSeed ^ octave.salt(),
                octave.cellSize(),
                -octave.amplitude(),
                octave.amplitude()
            );
            var batch = TerrainBatch.rectangle(spec, x, z, ChunkTerrain.EDGE, ChunkTerrain.EDGE);
            var result = Objects.requireNonNull(engine.sample(batch));
            if (result.batch() != batch) {
                throw new IllegalArgumentException("Terrain result belongs to another request");
            }
            for (int i = 0; i < surfaces.length; i++) {
                surfaces[i] += result.height(i);
            }
        }
        var planned = new ChunkTerrain(bounds, profile, surfaces);
        if (capacity == 0) {
            return planned;
        }
        synchronized (fifo) {
            var previous = cache.get(key);
            if (previous != null) {
                return previous;
            }
            while (fifo.size() >= capacity) {
                cache.remove(fifo.removeFirst());
            }
            cache.put(key, planned);
            fifo.addLast(key);
            return planned;
        }
    }

    public ChunkTerrain.Column column(long seed, int blockX, int blockZ, WorldBounds bounds) {
        return plan(
            seed,
            Math.floorDiv(blockX, ChunkTerrain.EDGE),
            Math.floorDiv(blockZ, ChunkTerrain.EDGE),
            bounds
        )
            .column(
                Math.floorMod(blockX, ChunkTerrain.EDGE),
                Math.floorMod(blockZ, ChunkTerrain.EDGE)
            );
    }

    public int cachedChunks() {
        return cache.size();
    }

    public void clear() {
        synchronized (fifo) {
            fifo.clear();
            cache.clear();
        }
    }
}
