package me.blueslime.meteor.messaging.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;
import java.time.Duration;

/**
 * Optional persistent event deduplication. A claim owns a temporary processing lease. Completion
 * stores a durable marker. Claim expiry permits recovery after a crash. This is not an atomic
 * transaction with arbitrary business side effects.
 */
public interface EventInbox {
    enum Status {
        ACQUIRED,
        COMPLETED,
        BUSY,
        CONFLICT
    }

    record Key(
        NamespacedKey receiver,
        NamespacedKey sender,
        UUID messageId
    ) {
        public Key {
            Objects.requireNonNull(receiver);
            Objects.requireNonNull(sender);
            Objects.requireNonNull(messageId);
        }
    }

    record Lease(
        Key key,
        UUID token,
        String sha256
    ) {
        public Lease {
            Objects.requireNonNull(key);
            Objects.requireNonNull(token);
            if (!Objects.requireNonNull(sha256).matches("[a-f0-9]{64}")) {
                throw new IllegalArgumentException("SHA-256 digest required");
            }
        }
    }

    record Claim(
        Status status,
        Optional<Lease> lease
    ) {
        public Claim {
            Objects.requireNonNull(status);
            Objects.requireNonNull(lease);
            if ((status == Status.ACQUIRED) != lease.isPresent()) {
                throw new IllegalArgumentException("Invalid inbox claim");
            }
        }

        public static Claim of(Status status) {
            return new Claim(status, Optional.empty());
        }

        public static Claim acquired(Lease lease) {
            return new Claim(Status.ACQUIRED, Optional.of(lease));
        }
    }

    Claim acquire(Key key, String sha256);

    /** Optional renewal cadence. Runtime renews while a selected handler remains active. */
    default Optional<Duration> renewalInterval() {
        return Optional.empty();
    }

    default boolean renew(Lease lease) {
        return false;
    }

    /** True only when the processing lease still belongs to this claimant. */
    boolean complete(Lease lease);

    /** Release a failed attempt without deleting a replacement claimant's lease. */
    boolean release(Lease lease);
}
