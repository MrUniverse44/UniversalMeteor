package me.blueslime.meteor.minecraft.ui.api;

/**
 * Detached Minecraft inventory interaction. Unknown future native gestures are deliberately mapped
 * to UNKNOWN and still pass the menu's authorization. A semantic adapter must never convert an
 * unrelated gesture to LEFT.
 */
public enum MenuClick {
    LEFT,
    SHIFT_LEFT,
    RIGHT,
    SHIFT_RIGHT,
    WINDOW_BORDER_LEFT,
    WINDOW_BORDER_RIGHT,
    MIDDLE,
    NUMBER_KEY,
    DOUBLE_CLICK,
    DROP,
    CONTROL_DROP,
    CREATIVE,
    SWAP_OFFHAND,
    UNKNOWN;

    public static MenuClick fromNativeName(String nativeName) {
        if (nativeName == null) {
            return UNKNOWN;
        }
        try {
            return valueOf(nativeName);
        } catch (IllegalArgumentException ignored) {
            return UNKNOWN;
        }
    }
}
