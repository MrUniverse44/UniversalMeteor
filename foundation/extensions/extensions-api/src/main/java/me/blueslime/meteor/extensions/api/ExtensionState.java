package me.blueslime.meteor.extensions.api;

/** Runtime state vocabulary. BLOCKED indicates teardown has not safely retired. */
public enum ExtensionState {
    STAGED,
    LOADED,
    STARTING,
    ACTIVE,
    STOPPING,
    INACTIVE,
    FAILED,
    BLOCKED,
    UNLOADED
}
