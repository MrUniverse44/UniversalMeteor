package me.blueslime.meteor.core.lifecycle;

/** The operation that produced a failure or is executing in a context. */
public enum LifecyclePhase {
    START,
    STOP,
    RESOURCE_CLOSE
}
