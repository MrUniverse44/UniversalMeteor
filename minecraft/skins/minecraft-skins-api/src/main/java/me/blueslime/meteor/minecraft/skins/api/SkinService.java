package me.blueslime.meteor.minecraft.skins.api;

import java.util.Optional;
import java.util.concurrent.CompletionStage;

public interface SkinService extends AutoCloseable {
    Optional<SkinTexture> cached(SkinRequest request);

    CompletionStage<Optional<SkinTexture>> resolve(SkinRequest request);

    void invalidate(SkinRequest request);

    @Override
    void close();
}
