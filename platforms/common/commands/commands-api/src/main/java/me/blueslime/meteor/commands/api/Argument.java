package me.blueslime.meteor.commands.api;

import java.util.Objects;

/**
 * Optional arguments are trailing only. GREEDY is last and joins decoded tokens with single spaces.
 */
public record Argument<T>(
    ArgumentKey<T> key,
    ArgumentType<T> type,
    boolean required,
    Mode mode
) {
    public enum Mode {
        SINGLE,
        GREEDY
    }

    public Argument {
        Objects.requireNonNull(key);
        Objects.requireNonNull(type);
        Objects.requireNonNull(mode);
    }

    public static <T> Argument<T> required(ArgumentKey<T> key, ArgumentType<T> type) {
        return new Argument<>(key, type, true, Mode.SINGLE);
    }

    public static <T> Argument<T> optional(ArgumentKey<T> key, ArgumentType<T> type) {
        return new Argument<>(key, type, false, Mode.SINGLE);
    }

    public static Argument<String> greedy(ArgumentKey<String> key, boolean required) {
        return new Argument<>(key, ArgumentTypes.STRING, required, Mode.GREEDY);
    }
}
