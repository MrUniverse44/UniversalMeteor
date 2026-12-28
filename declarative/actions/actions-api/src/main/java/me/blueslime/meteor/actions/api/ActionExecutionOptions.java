package me.blueslime.meteor.actions.api;

import java.util.*;

/** Admission for independent programs. Default serializes all invocations of one player. */
public record ActionExecutionOptions(
    Optional<String> serialKey,
    Optional<String> coalesceKey,
    Overflow overflow,
    boolean independent
) {
    public enum Overflow {
        REJECT,
        DROP_NEWEST,
        DROP_OLDEST,
        COALESCE
    }

    public ActionExecutionOptions {
        serialKey = checked(serialKey);
        coalesceKey = checked(coalesceKey);
        Objects.requireNonNull(overflow);
        if (independent && (serialKey.isPresent() || coalesceKey.isPresent())) {
            throw new IllegalArgumentException("Independent invocation has no serialization key");
        }
        if (overflow == Overflow.COALESCE && coalesceKey.isEmpty()) {
            throw new IllegalArgumentException("Coalescing requires a key");
        }
    }

    private static Optional<String> checked(Optional<String> v) {
        Objects.requireNonNull(v)
            .ifPresent(
                s -> {
                    if (s.isBlank() || s.length() > 128) {
                        throw new IllegalArgumentException("Invalid dispatch key");
                    }
                }
            );
        return v;
    }

    public static ActionExecutionOptions defaults() {
        return new ActionExecutionOptions(
            Optional.empty(),
            Optional.empty(),
            Overflow.REJECT,
            false
        );
    }

    public static ActionExecutionOptions serialized(String key, Overflow overflow) {
        return new ActionExecutionOptions(Optional.of(key), Optional.empty(), overflow, false);
    }

    public static ActionExecutionOptions coalesce(String lane, String key) {
        return new ActionExecutionOptions(
            Optional.of(lane),
            Optional.of(key),
            Overflow.COALESCE,
            false
        );
    }

    public static ActionExecutionOptions parallel() {
        return new ActionExecutionOptions(
            Optional.empty(),
            Optional.empty(),
            Overflow.REJECT,
            true
        );
    }
}
