package me.blueslime.meteor.core.events;

/** Listener exception policy. Priority and ordering are the same for both choices. */
public enum DispatchPolicy {
    CONTINUE_ON_ERROR,
    FAIL_FAST
}
