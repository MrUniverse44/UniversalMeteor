package me.blueslime.meteor.core.lifecycle;

public enum LifecycleState {
    NEW,
    STARTING,
    RUNNING,
    STOPPING,
    STOPPED,
    FAILED;

    /** Terminal for a coordinator. Build a new coordinator for another activation. */
    public boolean isTerminal() {
        return this == STOPPED || this == FAILED;
    }
}
