package me.blueslime.meteor.container.api;

import java.util.Map;
import java.util.Optional;

public interface ServiceRegistry extends ServiceResolver, AutoCloseable {
    /**
     * Registers an instance under an exact service key and returns its ownership handle.
     * The handle identifies the registration rather than any later replacement.
     */
    <T> RegistrationHandle<T> register(ServiceKey<T> key, T instance, RegistrationOptions options);

    /**
     * Replaces the binding for the exact key and returns the previous value when present.
     */
    <T> Optional<T> replace(ServiceKey<T> key, T instance, RegistrationOptions options);

    <T> Optional<T> unregister(ServiceKey<T> key);

    /**
     * Removes registrations associated with the specified owner.
     */
    int unregisterOwner(Object owner);

    /**
     * Returns a point-in-time view of the registered service bindings.
     */
    Map<ServiceKey<?>, ServiceBinding<?>> snapshot();

    /**
     * Creates a missing service once per key during concurrent requests. Factories must be
     * synchronous. Unrelated keys may be constructed concurrently. Dependencies resolved through
     * this registry are cycle-checked across threads. Factories must not create external wait
     * cycles (for example, joining a task that resolves their own key). Explicit unregister, owner
     * retirement and shutdown invalidate pending construction. Factories remain responsible for
     * closing any resources they allocate on failure. An explicit registration or replacement of a
     * reserved key by another thread fails rather than silently replacing a service under
     * construction.
     */
    <T> T getOrCreate(
        ServiceKey<T> key,
        ServiceFactory<? extends T> factory,
        RegistrationOptions options
    );

    default <T> RegistrationHandle<T> register(ServiceKey<T> key, T value) {
        return register(key, value, RegistrationOptions.DEFAULT);
    }

    default <T> RegistrationHandle<T> register(Class<T> type, T value) {
        return register(ServiceKey.of(type), value);
    }

    default <T> RegistrationHandle<T> register(Class<T> type, String id, T value) {
        return register(ServiceKey.of(type, id), value);
    }

    default <T> Optional<T> replace(ServiceKey<T> key, T value) {
        return replace(key, value, RegistrationOptions.DEFAULT);
    }

    default <T> T getOrCreate(ServiceKey<T> key, ServiceFactory<? extends T> factory) {
        return getOrCreate(key, factory, RegistrationOptions.DEFAULT);
    }

    @Override
    void close();
}
