package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.extensions.api.ExtensionDescriptorCodec;

/** Bounds compressed input, uncompressed validation and metadata discovery. */
public record LoaderLimits(
    long archiveBytes,
    long expandedBytes,
    long entryBytes,
    int entries,
    int descriptorBytes,
    int classBytes,
    int entrypoints
) {
    public LoaderLimits {
        if (archiveBytes <= 0
            || expandedBytes <= 0
            || entryBytes <= 0
            || entryBytes > expandedBytes
            || entries <= 0
            || descriptorBytes <= 0
            || descriptorBytes == Integer.MAX_VALUE
            || descriptorBytes > entryBytes
            || classBytes <= 0
            || classBytes == Integer.MAX_VALUE
            || classBytes > entryBytes
            || entrypoints <= 0
            || entrypoints > 1024) {
            throw new IllegalArgumentException("Invalid loader limits");
        }
    }

    public static LoaderLimits defaults() {
        return new LoaderLimits(
            128L << 20,
            512L << 20,
            64L << 20,
            32768,
            ExtensionDescriptorCodec.DEFAULT_INDEX_BYTES,
            8 << 20,
            ExtensionDescriptorCodec.DEFAULT_ENTRYPOINT_LIMIT
        );
    }
}
