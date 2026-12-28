package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.List;
import java.util.Objects;

/** Scalar diagnostics: runtime snapshots never retain a module Throwable, Class or instance. */
public record OperationReport(
    String operation,
    NamespacedKey artifact,
    Outcome outcome,
    List<String> diagnostics
) {
    public enum Outcome {
        SUCCESS,
        REJECTED,
        FAILED,
        ROLLED_BACK,
        BLOCKED,
        BUSY
    }

    public OperationReport {
        Objects.requireNonNull(operation);
        Objects.requireNonNull(outcome);
        diagnostics = List.copyOf(diagnostics);
    }

    public boolean successful() {
        return outcome == Outcome.SUCCESS;
    }
}
