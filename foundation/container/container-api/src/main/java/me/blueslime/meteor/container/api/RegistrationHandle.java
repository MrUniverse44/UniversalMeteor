package me.blueslime.meteor.container.api;

/**
 * Removes only the binding that produced this handle. Closing a stale handle after replacement is
 * harmless. Closing a handle does not close the service object.
 */
public interface RegistrationHandle<T> extends AutoCloseable {
    ServiceKey<T> key();

    T value();

    @Override
    void close();
}
