package me.blueslime.meteor.storage.migration;

/**
 * Bounds the detached migration snapshot, including external naming records and transformed output.
 */
public record MigrationLimits(
    int records,
    int aliases,
    int recordBytes,
    long totalBytes
) {
    public static final MigrationLimits DEFAULT = new MigrationLimits(10_000, 100_000, 2_000_000, 64L << 20);

    public MigrationLimits {
        if (records < 1
            || records > 100_000
            || aliases < 0
            || aliases > 1_000_000
            || recordBytes < 1
            || recordBytes > 4_000_000
            || totalBytes < recordBytes
            || totalBytes > (512L << 20)) {
            throw new IllegalArgumentException("Invalid migration limits");
        }
    }
}
