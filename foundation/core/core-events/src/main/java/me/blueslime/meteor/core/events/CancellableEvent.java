package me.blueslime.meteor.core.events;

/**
 * Mutable, synchronous-only event contract. Cancellation can be changed by later opted-in
 * listeners.
 */
public interface CancellableEvent extends Event {
    /** Side-effect-free observation. Must not throw. */
    boolean isCancelled();

    void setCancelled(boolean cancelled);

    default void cancel() {
        setCancelled(true);
    }
}
