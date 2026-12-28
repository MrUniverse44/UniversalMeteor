package me.blueslime.meteor.storage.api;

/**
 * Explicit uniqueness policy. Missing/null are exempt. ALIAS accepts String or array of Strings,
 * normalized with Locale.ROOT, and prevents two records from claiming the same alias.
 */
public enum UniquePolicy {
    NONE,
    EXACT,
    ALIAS
}
