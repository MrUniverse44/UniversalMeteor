package me.blueslime.meteor.minecraft.virtualentities.api;

import java.util.function.Consumer;

/** Callbacks are observations on an owned worker, never on the network or native world lane. */
public interface VirtualInteractionSource {
    AutoCloseable subscribe(Consumer<VirtualInteraction> listener);
}
