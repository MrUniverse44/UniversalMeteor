package me.blueslime.meteor.core.api;

import java.time.Duration;

/**
 * Neutral external-work lifetime. Trusted adapters seal admission without blocking, then prove that
 * accepted callbacks have physically retired before releasing resources. Shutdown/close must be
 * idempotent. A timeout must not pretend work stopped.
 */
public interface QuiescentScope extends AutoCloseable {
    void shutdown();

    int outstanding();

    boolean awaitIdle(Duration timeout) throws InterruptedException;

    @Override
    void close();
}
