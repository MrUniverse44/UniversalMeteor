package me.blueslime.meteor.storage.api;

/** Make expensive scans opt-in at the operation boundary where needed (nativeOnly). */
public enum QueryMode {
    ALLOW_BOUNDED_SCAN,
    REQUIRE_NATIVE
}
