package me.blueslime.meteor.core.events;

/** Higher priority first. Equal priority in subscription order. */
public enum EventPriority {
    HIGHEST,
    HIGH,
    NORMAL,
    LOW,
    LOWEST
}
