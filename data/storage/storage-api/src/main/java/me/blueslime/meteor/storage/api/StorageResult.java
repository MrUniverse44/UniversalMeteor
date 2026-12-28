package me.blueslime.meteor.storage.api;

import java.util.*;
import java.util.function.Function;

/** Expected business outcomes. Exceptional backend/mapping failures remain exceptions. */
public record StorageResult<T>(
    Status status,
    Optional<T> previous,
    Optional<T> current
) {
    public enum Status {
        APPLIED,
        NO_CHANGE,
        NOT_FOUND,
        CONFLICT,
        CONDITION_FAILED
    }

    public StorageResult {
        Objects.requireNonNull(status);
        Objects.requireNonNull(previous);
        Objects.requireNonNull(current);
    }

    public boolean applied() {
        return status == Status.APPLIED;
    }

    public <U> StorageResult<U> map(Function<T, U> mapper) {
        return new StorageResult<>(status, previous.map(mapper), current.map(mapper));
    }

    public static <T> StorageResult<T> of(Status status, T previous, T current) {
        return new StorageResult<>(
            status,
            Optional.ofNullable(previous),
            Optional.ofNullable(current)
        );
    }
}
