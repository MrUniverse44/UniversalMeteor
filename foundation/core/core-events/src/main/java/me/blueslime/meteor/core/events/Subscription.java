package me.blueslime.meteor.core.events;

import me.blueslime.meteor.core.api.NamespacedKey;

/** Own individual subscriptions with try-with-resources or a LifecycleContext. */
public interface Subscription extends AutoCloseable {
    long id();

    NamespacedKey owner();

    boolean isActive();

    /** Idempotent. A listener already claimed by a dispatch may finish after close. */
    @Override
    void close();
}
