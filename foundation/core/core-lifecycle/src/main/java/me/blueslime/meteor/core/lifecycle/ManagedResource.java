package me.blueslime.meteor.core.lifecycle;

/**
 * Cleanup action for a resource that has no AutoCloseable API, e.g. cancel a task or unregister a
 * listener. Register it with LifecycleContext.defer.
 */
@FunctionalInterface
public interface ManagedResource extends AutoCloseable {
    @Override
    void close() throws Exception;
}
