package me.blueslime.meteor.minecraft.network.api;

import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.status.api.*;
import java.time.*;
import java.util.*;

public interface BackendDirectory {
    record Backend(
        ServerId id,
        String nativeName,
        ServerEndpoint endpoint,
        UUID incarnation
    ) {
        public Backend {
            Objects.requireNonNull(id);
            if (Objects.requireNonNull(nativeName).isBlank()) {
                throw new IllegalArgumentException("Empty server name");
            }
            Objects.requireNonNull(endpoint);
            Objects.requireNonNull(incarnation);
        }
    }

    enum Health {
        UNKNOWN,
        REACHABLE,
        UNREACHABLE
    }

    enum Freshness {
        UNKNOWN,
        FRESH,
        STALE
    }

    enum FailurePhase {
        DNS,
        CONNECT,
        WRITE,
        READ,
        PROTOCOL,
        UNSPECIFIED
    }

    record Failure(
        FailurePhase phase,
        boolean timeout
    ) {
        public Failure {
            Objects.requireNonNull(phase);
        }

        /** A TCP connection was established, but the Java status response was not usable. */
        public boolean tcpReached() {
            return phase == FailurePhase.WRITE
                || phase == FailurePhase.READ
                || phase == FailurePhase.PROTOCOL;
        }
    }

    record Observation(
        Health health,
        Instant observedAt,
        Optional<StatusSnapshot> status,
        Optional<Duration> elapsed,
        Optional<Failure> failure
    ) {
        public Observation(
            Health health,
            Instant observedAt,
            Optional<StatusSnapshot> status,
            Optional<Duration> elapsed
        ) {
            this(health, observedAt, status, elapsed, Optional.empty());
        }

        public Observation {
            Objects.requireNonNull(health);
            Objects.requireNonNull(observedAt);
            Objects.requireNonNull(status);
            Objects.requireNonNull(elapsed);
            Objects.requireNonNull(failure);
            if ((health == Health.REACHABLE) != status.isPresent()
                || ((health == Health.REACHABLE) != elapsed.isPresent())
                || health != Health.UNREACHABLE && failure.isPresent()) {
                throw new IllegalArgumentException("Invalid health observation");
            }
            if (elapsed.isPresent() && elapsed.get().isNegative()) {
                throw new IllegalArgumentException("Negative latency");
            }
        }

        public static Observation unknown() {
            return new Observation(
                Health.UNKNOWN,
                Instant.EPOCH,
                Optional.empty(),
                Optional.empty()
            );
        }

        public Freshness freshness(Instant now, Duration ttl) {
            Objects.requireNonNull(now);
            Objects.requireNonNull(ttl);
            if (ttl.isNegative() || ttl.isZero()) {
                throw new IllegalArgumentException("Positive TTL required");
            }
            if (health == Health.UNKNOWN) {
                return Freshness.UNKNOWN;
            }
            // A wall-clock correction must not make an old observation permanently fresh.
            Duration age = Duration.between(observedAt, now);
            return age.isNegative() || age.compareTo(ttl) >= 0 ? Freshness.STALE : Freshness.FRESH;
        }
    }

    record Entry(
        Backend backend,
        Observation observation,
        long probeSequence
    ) {
        public Entry {
            Objects.requireNonNull(backend);
            Objects.requireNonNull(observation);
            if (probeSequence < 0) {
                throw new IllegalArgumentException("Negative sequence");
            }
        }
    }

    record Snapshot(
        long revision,
        Map<ServerId, Entry> backends
    ) {
        public Snapshot {
            backends = Map.copyOf(backends);
            if (revision < 0) {
                throw new IllegalArgumentException("Negative revision");
            }
        }
    }

    record ProbeTicket(
        Backend backend,
        long sequence
    ) {
        public ProbeTicket {
            Objects.requireNonNull(backend);
            if (sequence < 1) {
                throw new IllegalArgumentException("Invalid sequence");
            }
        }
    }

    Snapshot snapshot();

    default Optional<Entry> find(ServerId id) {
        return Optional.ofNullable(snapshot().backends().get(id));
    }

    interface Mutable extends BackendDirectory {
        void register(Backend backend);

        boolean unregister(ServerId id, UUID incarnation);

        Optional<ProbeTicket> beginProbe(ServerId id);

        boolean completeProbe(ProbeTicket ticket, Observation result);
    }
}
