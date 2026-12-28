package me.blueslime.meteor.messaging.auth.ed25519;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.api.AcknowledgedMessageTransport.Disposition;
import me.blueslime.meteor.messaging.codec.MessageCodec;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Optional transport decorator. Signed ASCII frames preserve binary Pub/Sub and UTF-8 Streams
 * compatibility. Unsigned, malformed, unknown-key and spoofed frames are rejected before the
 * application runtime sees them. Verification executes on bounded CPU workers, never on the broker
 * delivery callback.
 */
public final class AuthenticatedTransports {
    private AuthenticatedTransports() {}

    public record Limits(
        int outerWireBytes,
        int workers,
        int maxOutstanding,
        long maxRetainedBytes,
        Duration drainTimeout
    ) {
        public Limits {
            Objects.requireNonNull(drainTimeout);
            if (outerWireBytes < 512
                || outerWireBytes > 8 * 1024 * 1024
                || workers < 1
                || workers > 64
                || maxOutstanding < workers
                || maxOutstanding > 4096
                || maxRetainedBytes < outerWireBytes
                || maxRetainedBytes > 512L * 1024 * 1024
                || drainTimeout.isZero()
                || drainTimeout.isNegative()) {
                throw new IllegalArgumentException("Invalid authentication limits");
            }
        }

        public static Limits defaults() {
            return new Limits(1_048_576, 2, 128, 32L * 1024 * 1024, Duration.ofSeconds(5));
        }
    }

    /** Retains processing acknowledgements when the underlying transport supports them. */
    public static MessageTransport wrap(
        MessageTransport transport,
        Ed25519Keys keys,
        Limits limits
    ) {
        Objects.requireNonNull(transport);
        Objects.requireNonNull(keys);
        Objects.requireNonNull(limits);
        if (transport instanceof AcknowledgedMessageTransport durable) {
            if (durable.recipient().filter(node -> !node.equals(keys.node())).isPresent()) {
                throw new IllegalArgumentException(
                    "Durable recipient differs from signing identity"
                );
            }
            return new Durable(durable, keys, limits);
        }
        return new Volatile(transport, keys, limits);
    }

    public record Stats(
        long verified,
        long invalid,
        long rejected,
        long retainedWireBytes
    ) {}

    public static Optional<Stats> stats(MessageTransport transport) {
        return transport instanceof Base auth ? Optional.of(auth.stats()) : Optional.empty();
    }

    private abstract static class Base implements MessageTransport {
        private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
        private static final Base64.Decoder DECODER = Base64.getUrlDecoder();
        private final MessageTransport delegate;
        private final Ed25519Keys keys;
        private final Limits limits;
        private final int outer, inner;
        private final MessageCodec codec;
        private final TaskExecutor verification;
        private final AtomicLong retained = new AtomicLong();
        private final AtomicBoolean closed = new AtomicBoolean();
        private final LongAdder valid = new LongAdder(),
            invalid = new LongAdder(),
            rejected = new LongAdder();
        private boolean delegateClosed, workersClosed;

        Stats stats() {
            return new Stats(valid.sum(), invalid.sum(), rejected.sum(), retained.get());
        }

        Base(MessageTransport delegate, Ed25519Keys keys, Limits limits) {
            this.delegate = delegate;
            this.keys = keys;
            this.limits = limits;
            outer = Math.min(
                limits.outerWireBytes(),
                delegate.wireLimit().orElse(limits.outerWireBytes())
            );
            // M2. + canonical Base64URL + '.' + 86-character Ed25519 signature.
            inner = (outer - 90) * 3 / 4;
            if (inner < 256) {
                throw new IllegalArgumentException(
                    "Transport wire limit too small for authentication"
                );
            }
            codec = new MessageCodec(inner);
            verification = TaskExecutor.cpu(
                "meteor-message-signature",
                new TaskLimits(
                    limits.workers(),
                    limits.maxOutstanding(),
                    limits.drainTimeout()
                )
            );
        }

        @Override
        public OptionalInt wireLimit() {
            return OptionalInt.of(inner);
        }

        @Override
        public Receipt publish(byte[] wire) throws Exception {
            return publish(codec.decode(wire), wire);
        }

        @Override
        public Receipt publish(MessageEnvelope envelope, byte[] wire) throws Exception {
            if (closed.get()) {
                throw new IllegalStateException("Authenticated transport closed");
            }
            if (!keys.node().equals(envelope.sender())) {
                throw new SecurityException("Signing identity differs from sender");
            }
            if (wire.length > inner) {
                throw new IllegalArgumentException("Authenticated body exceeds wire limit");
            }
            // Route only by metadata actually included in the signed canonical body.
            var canonical = codec.decode(wire);
            if (!keys.node().equals(canonical.sender())) {
                throw new SecurityException("Canonical sender differs from signing identity");
            }
            String signed = "M2."
                + ENCODER.encodeToString(wire)
                + "."
                + ENCODER.encodeToString(keys.sign(wire));
            byte[] bytes = signed.getBytes(StandardCharsets.US_ASCII);
            if (bytes.length > outer) {
                throw new IllegalArgumentException("Signed message exceeds transport limit");
            }
            return delegate.publish(canonical, bytes);
        }

        private byte[] verified(byte[] bytes) {
            String signed = new String(bytes, StandardCharsets.US_ASCII);
            if (!signed.startsWith("M2.")) {
                throw new SecurityException("Unsigned messaging wire");
            }
            int dot = signed.lastIndexOf('.');
            if (dot <= 3 || signed.length() - dot - 1 != 86) {
                throw new SecurityException("Invalid signature frame");
            }
            byte[] body = DECODER.decode(signed.substring(3, dot));
            byte[] proof = DECODER.decode(signed.substring(dot + 1));
            var envelope = codec.decode(body);
            if (!keys.verify(envelope.sender(), body, proof)) {
                throw new SecurityException("Untrusted messaging signature");
            }
            return body;
        }

        private boolean reserve(int bytes) {
            long prior;
            do {
                prior = retained.get();
                if (bytes > limits.maxRetainedBytes() - prior) {
                    return false;
                }
            } while (!retained.compareAndSet(prior, prior + bytes));
            return true;
        }

        CompletionStage<Disposition> submit(
            byte[] wire,
            java.util.function.Function<byte[], CompletionStage<Disposition>> receiver
        ) {
            if (wire == null || wire.length > outer) {
                invalid.increment();
                return CompletableFuture.completedStage(Disposition.DISCARD);
            }
            if (closed.get() || !reserve(wire.length)) {
                rejected.increment();
                return null;
            }
            try {
                var detached = wire.clone();
                return verification
                    .submit(
                        token -> {
                            token.throwIfCancellationRequested();
                            final byte[] body;
                            try {
                                body = verified(detached);
                            } catch (RuntimeException badWire) {
                                invalid.increment();
                                return CompletableFuture.completedStage(
                                    Disposition.DISCARD
                                );
                            }
                            valid.increment();
                            return Objects.requireNonNull(receiver.apply(body));
                        }
                    )
                    .result()
                    .whenComplete((value, error) -> retained.addAndGet(-detached.length))
                    .thenCompose(TaskResult::orThrow)
                    .exceptionally(error -> Disposition.RETRY);
            } catch (RuntimeException error) {
                retained.addAndGet(-wire.length);
                rejected.increment();
                return null;
            } catch (Error error) {
                retained.addAndGet(-wire.length);
                throw error;
            }
        }

        @Override
        public synchronized void close() throws Exception {
            closed.set(true);
            verification.shutdown();
            Exception failure = null;
            if (!delegateClosed) {
                try {
                    delegate.close();
                    delegateClosed = true;
                } catch (Exception error) {
                    failure = error;
                }
            }
            if (!workersClosed) {
                try {
                    verification.close();
                    workersClosed = true;
                } catch (Exception error) {
                    if (failure == null) {
                        failure = error;
                    } else {
                        failure.addSuppressed(error);
                    }
                }
            }
            if (failure != null) {
                throw failure;
            }
        }
    }

    private static final class Volatile extends Base {
        private final MessageTransport delegate;

        Volatile(MessageTransport delegate, Ed25519Keys keys, Limits limits) {
            super(delegate, keys, limits);
            this.delegate = delegate;
        }

        @Override
        public void start(Receiver receiver) throws Exception {
            delegate.start(
                wire -> submit(
                    wire,
                    body -> CompletableFuture.completedStage(
                        receiver.accept(body)
                            ? Disposition.ACK
                            : Disposition.DEFER
                    )
                ) != null
            );
        }
    }

    private static final class Durable extends Base implements AcknowledgedMessageTransport {
        private final AcknowledgedMessageTransport delegate;

        Durable(AcknowledgedMessageTransport delegate, Ed25519Keys keys, Limits limits) {
            super(delegate, keys, limits);
            this.delegate = delegate;
        }

        @Override
        public Optional<NamespacedKey> recipient() {
            return delegate.recipient();
        }

        @Override
        public void startAcknowledged(DeliveryReceiver receiver) throws Exception {
            delegate.startAcknowledged(
                wire -> {
                    var stage = submit(wire, receiver::receive);
                    return stage == null
                        ? CompletableFuture.completedStage(Disposition.DEFER)
                        : stage;
                }
            );
        }
    }
}
