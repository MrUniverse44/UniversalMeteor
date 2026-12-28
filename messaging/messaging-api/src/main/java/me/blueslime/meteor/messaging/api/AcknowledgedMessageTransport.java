package me.blueslime.meteor.messaging.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Optional at-least-once transport. ACK is emitted after local processing (including publication of
 * a correlated reply), RETRY leaves the delivery available for another attempt, DEFER indicates
 * temporary admission/ownership pressure without a failed business attempt, and DISCARD terminates
 * a malformed, expired or unauthorized delivery. This does not make application side effects
 * exactly once: handlers must be idempotent.
 */
public interface AcknowledgedMessageTransport extends MessageTransport {
    enum Disposition {
        ACK,
        RETRY,
        DISCARD,
        DEFER
    }

    @FunctionalInterface
    interface DeliveryReceiver {
        CompletionStage<Disposition> receive(byte[] wire);
    }

    /** Stable consumer identity, when the broker uses node-specific routing. */
    default Optional<NamespacedKey> recipient() {
        return Optional.empty();
    }

    void startAcknowledged(DeliveryReceiver receiver) throws Exception;

    /** A direct Receiver connection retains the explicitly documented admission-only semantics. */
    @Override
    default void start(Receiver receiver) throws Exception {
        Objects.requireNonNull(receiver);
        startAcknowledged(
            wire -> CompletableFuture.completedFuture(
                receiver.accept(wire) ? Disposition.ACK : Disposition.DEFER
            )
        );
    }
}
