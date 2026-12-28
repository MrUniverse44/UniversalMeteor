package me.blueslime.meteor.core.lifecycle;

/**
 * One lifecycle activation. By default hooks run synchronously on the coordinator's caller thread.
 * Explicitly parallel-safe start hooks may run on a worker. Stop always runs on the caller. A stop
 * hook must tolerate partial startup, because it is also called on startup failure.
 */
@FunctionalInterface
public interface Lifecycle {
    void start(LifecycleContext context) throws Exception;

    /** Release logical activity. Owned resources remain available until this hook returns. */
    default void stop(LifecycleContext context) throws Exception {}
}
