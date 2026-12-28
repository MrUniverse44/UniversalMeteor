package me.blueslime.meteor.core.events;

/**
 * Explicit opt-in: implementations and referenced data must be safe to hand to a background thread.
 */
public interface AsyncEvent extends Event {}
