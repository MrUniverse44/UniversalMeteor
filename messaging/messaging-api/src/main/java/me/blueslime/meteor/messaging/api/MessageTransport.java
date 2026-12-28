package me.blueslime.meteor.messaging.api;

import java.util.OptionalInt;

/** Owned transport. Receive callback must only enqueue, never block a broker I/O thread. */
public interface MessageTransport extends AutoCloseable {
    enum Publication {
        VOLATILE_ACCEPTED,
        BROKER_CONFIRMED,
        DURABLE_ACCEPTED
    }

    /**
     * Confirmation is not confirmation of recipient handling. DURABLE_ACCEPTED indicates admission
     * to a retained broker stream/queue, not guaranteed disk fsync or unbounded retention.
     */
    record Receipt(
        Publication publication,
        OptionalInt subscribers
    ) {
        public Receipt {
            java.util.Objects.requireNonNull(publication);
            java.util.Objects.requireNonNull(subscribers);
            if (subscribers.isPresent() && subscribers.getAsInt() < 0) {
                throw new IllegalArgumentException("Negative subscriber count");
            }
        }
    }

    @FunctionalInterface
    interface Receiver {
        boolean accept(byte[] wire);
    }

    default OptionalInt wireLimit() {
        return OptionalInt.empty();
    }

    void start(Receiver receiver) throws Exception;

    Receipt publish(byte[] wire) throws Exception;

    /** Metadata allows native routing without decoding a second copy of the wire format. */
    default Receipt publish(MessageEnvelope envelope, byte[] wire) throws Exception {
        return publish(wire);
    }

    @Override
    void close() throws Exception;
}
