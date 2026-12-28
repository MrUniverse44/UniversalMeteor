package me.blueslime.meteor.storage.api;

/**
 * Projection format cannot silently mix with old writers. Rebuild only in an offline maintenance
 * window.
 */
public enum ProjectionUpgrade {
    REQUIRE_CURRENT,
    REBUILD_OFFLINE
}
