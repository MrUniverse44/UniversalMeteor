package me.blueslime.meteor.minecraft.status.api;

import java.util.*;

/** Native presentation is prepared on a suitable thread before publication. */
public record PreparedStatus<T>(
    StatusSnapshot snapshot,
    T nativePresentation
) {
    public PreparedStatus {
        Objects.requireNonNull(snapshot);
        Objects.requireNonNull(nativePresentation);
    }

    @FunctionalInterface
    public interface Source<T> {
        Optional<PreparedStatus<T>> current();
    }

    @FunctionalInterface
    public interface Compiler<T> {
        T prepare(StatusSnapshot snapshot) throws Exception;
    }
}
