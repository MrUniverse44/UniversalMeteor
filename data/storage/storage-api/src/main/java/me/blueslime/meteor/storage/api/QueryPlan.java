package me.blueslime.meteor.storage.api;

/**
 * Portable execution capability. DIRECT_IDENTITIES uses bounded primary-key reads, NATIVE executes
 * in the engine. NATIVE_CANDIDATES pushes down a conservative filter then evaluates a bounded
 * residual locally.
 */
public enum QueryPlan {
    DIRECT_IDENTITIES,
    NATIVE,
    NATIVE_CANDIDATES,
    BOUNDED_SCAN
}
