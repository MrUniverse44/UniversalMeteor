package me.blueslime.meteor.minecraft.virtualentities.api;

import java.util.UUID;
import java.util.concurrent.CompletionStage;

/** Same logical entity may have separate native IDs for each viewer. */
public interface VirtualEntityTransport extends AutoCloseable {
    CompletionStage<Void> spawn(UUID viewer, VirtualEntity entity);

    CompletionStage<Void> update(UUID viewer, VirtualEntity entity);

    CompletionStage<Void> destroy(UUID viewer, UUID entity);

    CompletionStage<Void> clear(UUID viewer);

    @Override
    void close();
}
