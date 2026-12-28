package me.blueslime.meteor.minecraft.transfer.api;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Correlatable receipt with explicit evidence. A sent request never proves target arrival. */
public record TransferReceipt(
    TransferRequest request,
    TransferService.Result result,
    Evidence evidence,
    Instant observedAt
) {
    public enum Evidence {
        CONNECTION_CONFIRMED,
        REQUEST_DISPATCHED,
        TERMINAL_REJECTION,
        OUTCOME_UNCERTAIN
    }

    public TransferReceipt {
        Objects.requireNonNull(request);
        Objects.requireNonNull(result);
        Objects.requireNonNull(evidence);
        Objects.requireNonNull(observedAt);
        if (evidence != evidence(result.status())) {
            throw new IllegalArgumentException("Receipt evidence inconsistent with result");
        }
    }

    public UUID requestId() {
        return request.requestId();
    }

    public static TransferReceipt of(TransferRequest request, TransferService.Result result) {
        return new TransferReceipt(request, result, evidence(result.status()), Instant.now());
    }

    private static Evidence evidence(TransferService.Status status) {
        return switch (status) {
        case CONNECTED, ALREADY_CONNECTED -> Evidence.CONNECTION_CONFIRMED;
        case REQUESTED -> Evidence.REQUEST_DISPATCHED;
        // External/native adapters may report FAILED after an uncertain dispatch. Do not claim
        // rejection.
        case FAILED, UNCERTAIN -> Evidence.OUTCOME_UNCERTAIN;
        default -> Evidence.TERMINAL_REJECTION;
        };
    }
}
