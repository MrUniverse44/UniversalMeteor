package me.blueslime.meteor.minecraft.transfer.api;

import java.util.Objects;
import java.util.concurrent.CompletionStage;

/**
 * Native requests distinguish confirmed backend connection from fire-and-forget client transfer.
 */
@FunctionalInterface
public interface TransferService {
    enum Status {
        CONNECTED,
        REQUESTED,
        ALREADY_CONNECTED,
        PLAYER_OFFLINE,
        UNKNOWN_SERVER,
        UNSUPPORTED,
        BUSY,
        DENIED,
        FAILED,
        CANCELLED,
        EXPIRED,
        SESSION_CHANGED,
        UNCERTAIN
    }

    record Result(
        Status status,
        String detail
    ) {
        public Result {
            Objects.requireNonNull(status);
            detail = Objects.requireNonNullElse(detail, "");
        }

        public static Result of(Status s) {
            return new Result(s, "");
        }
    }

    CompletionStage<Result> transfer(TransferRequest request);

    default CompletionStage<TransferReceipt> transferWithReceipt(TransferRequest request) {
        return transfer(request).thenApply(result -> TransferReceipt.of(request, result));
    }
}
