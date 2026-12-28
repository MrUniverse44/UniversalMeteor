package me.blueslime.meteor.messaging.rabbitmq.durable;

import com.rabbitmq.client.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.AcknowledgedMessageTransport;
import me.blueslime.meteor.messaging.api.MessageEnvelope;
import me.blueslime.meteor.messaging.codec.MessageCodec;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

/**
 * Optional durable RabbitMQ topic exchange, stable node queues and processing ACKs. Retries are
 * published to the same node after bounded backoff and confirmed before the original is ACKed.
 * Duplicates are possible across failure/recovery boundaries.
 */
public final class RabbitMqDurableTransport implements AcknowledgedMessageTransport {
    public record Settings(
        int prefetch,
        int maxQueueEntries,
        long maxQueueBytes,
        int maxWireBytes,
        int maxAttempts,
        Duration retryDelay,
        Duration confirmTimeout,
        Duration shutdownTimeout,
        boolean allBroadcastTopics,
        Set<NamespacedKey> broadcastTopics
    ) {
        public Settings {
            Objects.requireNonNull(retryDelay);
            Objects.requireNonNull(confirmTimeout);
            Objects.requireNonNull(shutdownTimeout);
            broadcastTopics = Set.copyOf(broadcastTopics);
            if (prefetch < 1
                || prefetch > 256
                || maxQueueEntries < prefetch
                || maxQueueEntries > 1_000_000
                || maxWireBytes < 256
                || maxWireBytes > 8 * 1024 * 1024
                || maxQueueBytes < maxWireBytes
                || maxQueueBytes > 64L * 1024 * 1024 * 1024
                || maxAttempts < 1
                || maxAttempts > 100
                || retryDelay.toMillis() < 50
                || retryDelay.toMillis() > 60_000
                || confirmTimeout.toMillis() < 100
                || confirmTimeout.toMillis() > 120_000
                || shutdownTimeout.toMillis() < 100
                || shutdownTimeout.toMillis() > 120_000
                || broadcastTopics.size() > 1024
                || allBroadcastTopics && !broadcastTopics.isEmpty()) {
                throw new IllegalArgumentException("Invalid durable RabbitMQ limits");
            }
        }

        public static Settings defaults() {
            return new Settings(
                32,
                10_000,
                256L * 1024 * 1024,
                1_048_576,
                8,
                Duration.ofMillis(250),
                Duration.ofSeconds(5),
                Duration.ofSeconds(10),
                true,
                Set.of()
            );
        }
    }

    public record Stats(
        long delivered,
        long acknowledged,
        long discarded,
        long retried,
        long deferred,
        long deadLettered,
        long brokerFailures
    ) {}

    private static final String ATTEMPT = "meteor-attempt", EXPIRES = "meteor-expires";
    private final ConnectionFactory factory;
    private final Settings settings;
    private final NamespacedKey node;
    private final String exchange, queue, deadExchange, deadQueue, routePrefix;
    private final MessageCodec decoder;
    private final ScheduledThreadPoolExecutor completions;
    private final Object publishLock = new Object();
    private final AtomicBoolean returned = new AtomicBoolean();
    private final AtomicLong generation = new AtomicLong();
    private final LongAdder delivered = new LongAdder(),
        acknowledged = new LongAdder(),
        discarded = new LongAdder(),
        retried = new LongAdder(),
        deferred = new LongAdder(),
        deadLettered = new LongAdder(),
        brokerFailures = new LongAdder();
    private volatile boolean closed;
    private volatile Connection connection;
    private volatile Channel publisher, consumer;
    private String tag;

    public RabbitMqDurableTransport(
        String uri,
        String namespace,
        NamespacedKey node,
        Settings settings
    ) throws Exception {
        this.settings = Objects.requireNonNull(settings);
        this.node = Objects.requireNonNull(node);
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")) {
            throw new IllegalArgumentException("Invalid RabbitMQ namespace");
        }
        exchange = namespace + ".meteor.durable.v1";
        routePrefix = "node." + hash(node);
        queue = exchange + "." + hash(node);
        deadExchange = exchange + ".dead";
        deadQueue = deadExchange + "." + hash(node);
        decoder = new MessageCodec(settings.maxWireBytes());
        factory = new ConnectionFactory();
        factory.setUri(uri);
        factory.setConnectionTimeout((int) settings.confirmTimeout().toMillis());
        factory.setHandshakeTimeout((int) settings.confirmTimeout().toMillis());
        factory.setRequestedHeartbeat(15);
        factory.setAutomaticRecoveryEnabled(true);
        factory.setTopologyRecoveryEnabled(true);
        factory.setNetworkRecoveryInterval(1000);
        completions = new ScheduledThreadPoolExecutor(
            1,
            Thread.ofVirtual()
                .name("meteor-rabbit-delivery-", 0)
                .inheritInheritableThreadLocals(false)
                .factory()
        );
        completions.setRemoveOnCancelPolicy(true);
        completions.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public OptionalInt wireLimit() {
        return OptionalInt.of(settings.maxWireBytes());
    }

    @Override
    public Optional<NamespacedKey> recipient() {
        return Optional.of(node);
    }

    public String queue() {
        return queue;
    }

    public String deadLetterQueue() {
        return deadQueue;
    }

    public String exchange() {
        return exchange;
    }

    public Stats stats() {
        return new Stats(
            delivered.sum(),
            acknowledged.sum(),
            discarded.sum(),
            retried.sum(),
            deferred.sum(),
            deadLettered.sum(),
            brokerFailures.sum()
        );
    }

    @Override
    public synchronized void startAcknowledged(DeliveryReceiver receiver) throws Exception {
        Objects.requireNonNull(receiver);
        if (connection != null || closed) {
            throw new IllegalStateException("Durable RabbitMQ transport already started/closed");
        }
        try {
            connection = factory.newConnection("meteor-durable-" + hash(node).substring(0, 12));
            if (connection instanceof Recoverable recoverable) {
                recoverable.addRecoveryListener(
                    new RecoveryListener() {
                        @Override
                        public void handleRecoveryStarted(Recoverable source) {
                            generation.incrementAndGet();
                        }

                        @Override
                        public void handleRecovery(Recoverable source) {}
                    }
                );
            }
            publisher = connection.createChannel();
            consumer = connection.createChannel();
            publisher.exchangeDeclare(exchange, BuiltinExchangeType.TOPIC, true);
            publisher.exchangeDeclare(deadExchange, BuiltinExchangeType.DIRECT, true);
            publisher.confirmSelect();
            publisher.addReturnListener(
                (ReturnListener) (replyCode, replyText, exchange, routingKey, properties, body) -> returned.set(true)
            );
            consumer.queueDeclare(
                queue,
                true,
                false,
                false,
                Map.of(
                    "x-max-length",
                    settings.maxQueueEntries(),
                    "x-max-length-bytes",
                    settings.maxQueueBytes(),
                    "x-overflow",
                    "reject-publish",
                    "x-message-ttl",
                    600_000
                )
            );
            // Directed requests and replies always route directly. Broadcast is optionally filtered
            // by topic at the broker.
            consumer.queueBind(queue, exchange, routePrefix + ".#");
            if (settings.allBroadcastTopics()) {
                consumer.queueBind(queue, exchange, "broadcast.#");
            } else {
                for (var topic : settings.broadcastTopics()) {
                    consumer.queueBind(queue, exchange, "broadcast." + hash(topic) + ".*");
                }
            }
            // Diagnostic dead letters are retained separately. Their bounds intentionally evict the
            // oldest.
            consumer.queueDeclare(
                deadQueue,
                true,
                false,
                false,
                Map.of(
                    "x-max-length",
                    settings.maxQueueEntries(),
                    "x-max-length-bytes",
                    settings.maxQueueBytes(),
                    "x-overflow",
                    "drop-head"
                )
            );
            consumer.queueBind(deadQueue, deadExchange, routePrefix);
            consumer.basicQos(settings.prefetch());
            tag = consumer.basicConsume(
                queue,
                false,
                (consumerTag, delivery) -> admit(delivery, receiver),
                consumerTag -> {}
            );
        } catch (Exception failure) {
            try {
                close();
            } catch (Exception cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
    }

    private void admit(Delivery delivery, DeliveryReceiver receiver) {
        if (closed) {
            return;
        }
        long epoch = generation.get();
        delivered.increment();
        CompletionStage<Disposition> stage;
        try {
            stage = delivery.getBody().length > settings.maxWireBytes()
                ? CompletableFuture.completedFuture(Disposition.DISCARD)
                : Objects.requireNonNull(receiver.receive(delivery.getBody()));
        } catch (RuntimeException failure) {
            stage = CompletableFuture.completedFuture(Disposition.RETRY);
        }
        stage.whenComplete(
            (result, failure) -> {
                if (closed || epoch != generation.get()) {
                    return;
                }
                var outcome = failure != null || result == null ? Disposition.RETRY : result;
                int attempt = attempt(delivery.getProperties());
                long delay = outcome == Disposition.DEFER
                    ? settings.retryDelay().toMillis()
                    : outcome == Disposition.RETRY
                        ? Math.min(
                            30_000L,
                            settings.retryDelay().toMillis()
                                * (1L << Math.min(attempt - 1, 6))
                        )
                        : 0;
                try {
                    completions.schedule(
                        () -> finish(delivery, epoch, outcome, attempt),
                        delay,
                        TimeUnit.MILLISECONDS
                    );
                } catch (RejectedExecutionException ignored) {
                    /* closing connection requeues unacknowledged deliveries */
                }
            }
        );
    }

    private int attempt(AMQP.BasicProperties properties) {
        var headers = properties.getHeaders();
        Object value = headers == null ? null : headers.get(ATTEMPT);
        return value instanceof Number n
            ? Math.max(1, Math.min(settings.maxAttempts(), n.intValue()))
            : 1;
    }

    private void finish(Delivery delivery, long epoch, Disposition outcome, int attempt) {
        if (closed || epoch != generation.get() || consumer == null || !consumer.isOpen()) {
            return;
        }
        long tag = delivery.getEnvelope().getDeliveryTag();
        try {
            if (outcome == Disposition.DEFER) {
                deferred.increment();
                consumer.basicNack(tag, false, true);
                return;
            }
            if (outcome == Disposition.RETRY) {
                // Broker routing metadata is retained independently of the application wire.
                // This allows optional authenticated wire decorators without decoding their body.
                var original = delivery.getProperties();
                var headers = original.getHeaders();
                Object expiry = headers == null ? null : headers.get(EXPIRES);
                long left = expiry instanceof Number n ? n.longValue() - System.currentTimeMillis() : 0;
                String route = delivery.getEnvelope().getRoutingKey();
                int separator = route.lastIndexOf('.'),
                    topicSeparator = separator < 0 ? -1 : route.lastIndexOf('.', separator - 1);
                String suffix = topicSeparator < 0 ? "" : route.substring(topicSeparator + 1);
                if (left < 1 || !suffix.matches("[a-f0-9]{64}\\.[1-9][0-9]{0,9}")) {
                    consumer.basicAck(tag, false);
                    discarded.increment();
                    return;
                }
                var metadata = new HashMap<String, Object>();
                metadata.put(EXPIRES, expiry);
                if (attempt >= settings.maxAttempts()) {
                    metadata.put(ATTEMPT, attempt);
                    metadata.put("meteor-original-route", route);
                    confirm(
                        deadExchange,
                        routePrefix,
                        true,
                        delivery.getBody(),
                        retryProperties(original, null, metadata)
                    );
                    deadLettered.increment();
                } else {
                    metadata.put(ATTEMPT, attempt + 1);
                    // A broadcast retry is private to the failing node, never a second fanout.
                    confirm(
                        exchange,
                        routePrefix + "." + suffix,
                        true,
                        delivery.getBody(),
                        retryProperties(original, Long.toString(left), metadata)
                    );
                    retried.increment();
                }
            } else if (outcome == Disposition.DISCARD) {
                discarded.increment();
            }
            if (!closed && epoch == generation.get()) {
                consumer.basicAck(tag, false);
                acknowledged.increment();
            }
        } catch (Exception failure) {
            brokerFailures.increment();
            // Confirm failure means the original delivery must remain available, even if duplicate
            // publication occurred.
            if (!closed && epoch == generation.get()) {
                try {
                    consumer.basicNack(tag, false, true);
                } catch (IOException ignored) {}
            }
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public Receipt publish(byte[] wire) throws Exception {
        return publish(decoder.decode(wire), wire);
    }

    @Override
    public Receipt publish(MessageEnvelope envelope, byte[] wire) throws Exception {
        Objects.requireNonNull(envelope);
        Objects.requireNonNull(wire);
        if (!node.equals(envelope.sender())) {
            throw new IllegalArgumentException("Envelope sender differs from transport node");
        }
        if (wire.length > settings.maxWireBytes()) {
            throw new IllegalArgumentException("RabbitMQ wire size exceeded");
        }
        String target = envelope.target().map(id -> "node." + hash(id)).orElse("broadcast");
        confirm(
            exchange,
            directedRoute(target, envelope),
            true,
            wire,
            properties(
                envelope,
                remaining(envelope),
                Map.of(
                    ATTEMPT,
                    1,
                    EXPIRES,
                    envelope.createdAt().plus(envelope.ttl()).toEpochMilli()
                )
            )
        );
        return new Receipt(Publication.DURABLE_ACCEPTED, OptionalInt.empty());
    }

    private static String directedRoute(String target, MessageEnvelope envelope) {
        return target + "." + hash(envelope.topic()) + "." + envelope.version();
    }

    private static String remaining(MessageEnvelope envelope) throws IOException {
        long millis = Duration.between(Instant.now(), envelope.createdAt().plus(envelope.ttl()))
            .toMillis();
        if (millis < 1) {
            throw new IOException("Message expired before broker publication");
        }
        return Long.toString(millis);
    }

    private static AMQP.BasicProperties properties(
        MessageEnvelope envelope,
        String expiration,
        Map<String, Object> headers
    ) {
        return new AMQP.BasicProperties.Builder()
            .contentType("application/json")
            .deliveryMode(2)
            .messageId(envelope.id().toString())
            .expiration(expiration)
            .headers(headers)
            .build();
    }

    private static AMQP.BasicProperties retryProperties(
        AMQP.BasicProperties original,
        String expiration,
        Map<String, Object> headers
    ) {
        return new AMQP.BasicProperties.Builder()
            .contentType(original.getContentType())
            .deliveryMode(2)
            .messageId(original.getMessageId())
            .expiration(expiration)
            .headers(headers)
            .build();
    }

    private void confirm(
        String exchange,
        String route,
        boolean mandatory,
        byte[] wire,
        AMQP.BasicProperties properties
    )
        throws Exception {
        synchronized (publishLock) {
            var channel = publisher;
            if (closed || channel == null || !channel.isOpen()) {
                throw new IOException("Durable RabbitMQ publisher unavailable");
            }
            returned.set(false);
            channel.basicPublish(exchange, route, mandatory, properties, wire);
            if (!channel.waitForConfirms(settings.confirmTimeout().toMillis())) {
                throw new IOException("RabbitMQ negatively acknowledged publication");
            }
            if (returned.get()) {
                throw new IOException("No durable RabbitMQ route for recipient");
            }
        }
    }

    private static String hash(NamespacedKey key) {
        try {
            return HexFormat.of()
                .formatHex(
                    MessageDigest.getInstance("SHA-256")
                        .digest(key.toString().getBytes(StandardCharsets.UTF_8))
                );
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
    }

    @Override
    public void close() throws Exception {
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
        }
        completions.shutdownNow();
        Exception failure = null;
        try {
            var channel = consumer;
            if (channel != null && channel.isOpen() && tag != null) {
                channel.basicCancel(tag);
            }
        } catch (Exception ex) {
            failure = ex;
        }
        try {
            var current = connection;
            if (current != null && current.isOpen()) {
                current.close((int) settings.shutdownTimeout().toMillis());
            }
        } catch (Exception ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        try {
            if (!completions.awaitTermination(
                settings.shutdownTimeout().toMillis(),
                TimeUnit.MILLISECONDS
            )) {
                throw new IllegalStateException("Durable RabbitMQ acknowledgements did not retire");
            }
        } catch (Exception ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
