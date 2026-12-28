package me.blueslime.meteor.extensions.api;

/** Declaration, not proof of safe unloading. Runtime/platform validation remains mandatory. */
public enum ReloadPolicy {
    RESTART_REQUIRED,
    HOT_RELOAD
}
