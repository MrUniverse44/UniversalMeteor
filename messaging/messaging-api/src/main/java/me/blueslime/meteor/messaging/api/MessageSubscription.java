package me.blueslime.meteor.messaging.api;

import java.time.Duration;

public interface MessageSubscription extends AutoCloseable {
    boolean active();

    /** Seal callbacks. A callback already admitted may still finish. */
    @Override
    void close();

    boolean awaitIdle(Duration timeout) throws InterruptedException;
}
