package me.blueslime.meteor.compute.api;

/**
 * A thread-safe bounded compute engine. Implementations must not retain request-owned memory. Calls
 * are synchronous CPU work. Use a dedicated CPU executor rather than game threads.
 */
public interface TerrainComputer extends AutoCloseable {
    String name();

    TerrainResult sample(TerrainBatch batch);

    @Override
    default void close() {}
}
