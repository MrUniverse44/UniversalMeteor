package me.blueslime.meteor.minecraft.skins.api;

import java.util.Optional;

/** Blocking provider invoked only by the skin worker scope. Empty means authoritative absence. */
@FunctionalInterface
public interface SkinProvider {
    Optional<SkinTexture> find(SkinRequest request) throws Exception;
}
