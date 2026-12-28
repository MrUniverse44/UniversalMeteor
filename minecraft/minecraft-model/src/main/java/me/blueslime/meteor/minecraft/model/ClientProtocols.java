package me.blueslime.meteor.minecraft.model;

import java.util.*;

/**
 * Optional protocol capability: detached wire identifiers, no adapter or protocol translation SDK.
 */
public interface ClientProtocols {
    record Version(
        int wireId,
        String name,
        String versionType,
        boolean snapshot
    ) {
        public Version {
            if (wireId < 0) {
                throw new IllegalArgumentException("Unknown protocol");
            }
            Objects.requireNonNull(name);
            Objects.requireNonNull(versionType);
        }
    }

    Optional<Version> version(PlayerId player);

    /** Advertised protocol paths, if provider exposes its accepted/supported set. */
    default Optional<List<Version>> advertised() {
        return Optional.empty();
    }
}
