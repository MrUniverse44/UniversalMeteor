package me.blueslime.meteor.messaging.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.DataValue;
import java.time.*;
import java.util.*;

/**
 * Immutable transport-independent, versioned message. Sender identity is only trusted within the
 * authenticated broker namespace.
 */
public record MessageEnvelope(
    UUID id,
    NamespacedKey sender,
    Optional<NamespacedKey> target,
    NamespacedKey topic,
    int version,
    Kind kind,
    Optional<UUID> correlation,
    Instant createdAt,
    Duration ttl,
    DataValue payload
) {
    public enum Kind {
        EVENT,
        REQUEST,
        REPLY,
        ERROR
    }

    public MessageEnvelope {
        Objects.requireNonNull(id);
        Objects.requireNonNull(sender);
        Objects.requireNonNull(target);
        Objects.requireNonNull(topic);
        Objects.requireNonNull(kind);
        Objects.requireNonNull(correlation);
        Objects.requireNonNull(createdAt);
        Objects.requireNonNull(ttl);
        Objects.requireNonNull(payload);
        if (version < 1
            || sender.toString().length() > 256
            || topic.toString().length() > 256
            || target.map(k -> k.toString().length() > 256).orElse(false)) {
            throw new IllegalArgumentException("Invalid message route/version");
        }
        if (ttl.isNegative()
            || ttl.toMillis() < 1
            || ttl.compareTo(Duration.ofMinutes(10)) > 0
            || !ttl.equals(Duration.ofMillis(ttl.toMillis()))
            || !createdAt.equals(Instant.ofEpochMilli(createdAt.toEpochMilli()))) {
            throw new IllegalArgumentException("Millisecond message TTL/timestamp required");
        }
        if (kind != Kind.EVENT && target.isEmpty()) {
            throw new IllegalArgumentException("Directed message required");
        }
        if ((kind == Kind.REPLY || kind == Kind.ERROR) != correlation.isPresent()) {
            throw new IllegalArgumentException("Invalid correlation");
        }
    }

    public boolean expired(Instant now) {
        return !now.isBefore(createdAt.plus(ttl));
    }

    public static MessageEnvelope event(
        NamespacedKey sender,
        Optional<NamespacedKey> target,
        NamespacedKey topic,
        int version,
        Instant now,
        Duration ttl,
        DataValue data
    ) {
        return new MessageEnvelope(
            UUID.randomUUID(),
            sender,
            target,
            topic,
            version,
            Kind.EVENT,
            Optional.empty(),
            Instant.ofEpochMilli(now.toEpochMilli()),
            ttl,
            data
        );
    }

    public static MessageEnvelope request(
        NamespacedKey sender,
        NamespacedKey target,
        NamespacedKey topic,
        int version,
        Instant now,
        Duration ttl,
        DataValue data
    ) {
        return new MessageEnvelope(
            UUID.randomUUID(),
            sender,
            Optional.of(target),
            topic,
            version,
            Kind.REQUEST,
            Optional.empty(),
            Instant.ofEpochMilli(now.toEpochMilli()),
            ttl,
            data
        );
    }

    public MessageEnvelope reply(
        NamespacedKey responder,
        Instant now,
        DataValue data,
        boolean error
    ) {
        if (kind != Kind.REQUEST || target.filter(responder::equals).isEmpty()) {
            throw new IllegalStateException("Not this receiver's request");
        }
        return new MessageEnvelope(
            UUID.randomUUID(),
            responder,
            Optional.of(sender),
            topic,
            version,
            error ? Kind.ERROR : Kind.REPLY,
            Optional.of(id),
            Instant.ofEpochMilli(now.toEpochMilli()),
            ttl,
            data
        );
    }
}
