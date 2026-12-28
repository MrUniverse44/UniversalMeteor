package me.blueslime.meteor.messaging.rabbitmq;

import me.blueslime.meteor.messaging.api.MessageTransport;
import com.rabbitmq.client.*;
import java.io.IOException;
import java.time.Duration;
import java.util.*;

/**
 * Native RabbitMQ fanout with exclusive ephemeral consumer queue and publisher confirms. Broker
 * confirms do not imply recipient delivery. ACK is local ingress admission, not business
 * completion.
 */
public final class RabbitMqTransport implements MessageTransport {
    private final ConnectionFactory factory;
    private final String exchange;
    private final Duration confirmTimeout;
    private volatile boolean closed;
    private Connection connection;
    private Channel publisher, consumer;
    private String tag;

    public RabbitMqTransport(String uri, String namespace, Duration timeout) throws Exception {
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")
            || timeout.isZero()
            || timeout.isNegative()
            || timeout.compareTo(Duration.ofMinutes(2)) > 0) {
            throw new IllegalArgumentException("Invalid RabbitMQ configuration");
        }
        exchange = namespace + ".meteor.messages.v1";
        confirmTimeout = timeout;
        factory = new ConnectionFactory();
        factory.setUri(uri);
        factory.setConnectionTimeout((int) timeout.toMillis());
        factory.setHandshakeTimeout((int) timeout.toMillis());
        factory.setRequestedHeartbeat(15);
        factory.setAutomaticRecoveryEnabled(true);
        factory.setTopologyRecoveryEnabled(true);
        factory.setNetworkRecoveryInterval(1000);
    }

    @Override
    public synchronized void start(Receiver receiver) throws Exception {
        Objects.requireNonNull(receiver);
        if (connection != null || closed) {
            throw new IllegalStateException("RabbitMQ transport already started/closed");
        }
        try {
            connection = factory.newConnection("meteor-messaging");
            publisher = connection.createChannel();
            consumer = connection.createChannel();
            publisher.exchangeDeclare(exchange, BuiltinExchangeType.FANOUT, false, false, null);
            publisher.confirmSelect();
            // A generated exclusive auto-delete queue avoids persistent orphaned node queues.
            String queue = consumer.queueDeclare(
                "",
                false,
                true,
                true,
                Map.of("x-max-length", 1024, "x-overflow", "drop-head")
            )
                .getQueue();
            consumer.queueBind(queue, exchange, "");
            consumer.basicQos(64);
            tag = consumer.basicConsume(
                queue,
                false,
                (consumerTag, delivery) -> {
                    boolean admitted = false;
                    try {
                        admitted = !closed && receiver.accept(delivery.getBody());
                    } catch (RuntimeException ignored) {}
                    long sequence = delivery.getEnvelope().getDeliveryTag();
                    try {
                        if (admitted) {
                            consumer.basicAck(sequence, false);
                        } else {
                            consumer.basicNack(sequence, false, false);
                        }
                    } catch (IOException ignored) {
                        /* broker shutdown/recovery clears old delivery tags */
                    }
                },
                consumerTag -> {}
            );
        } catch (Exception ex) {
            try {
                close();
            } catch (Exception cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    @Override
    public synchronized Receipt publish(byte[] wire) throws Exception {
        if (closed || publisher == null || !publisher.isOpen()) {
            throw new IOException("RabbitMQ publisher unavailable");
        }
        publisher.basicPublish(
            exchange,
            "",
            false,
            new AMQP.BasicProperties.Builder()
                .contentType("application/json")
                .deliveryMode(1)
                .build(),
            Objects.requireNonNull(wire)
        );
        publisher.waitForConfirmsOrDie(confirmTimeout.toMillis());
        return new Receipt(Publication.BROKER_CONFIRMED, OptionalInt.empty());
    }

    @Override
    public synchronized void close() throws Exception {
        closed = true;
        Exception failure = null;
        try {
            if (consumer != null && consumer.isOpen() && tag != null) {
                consumer.basicCancel(tag);
            }
        } catch (Exception ex) {
            failure = ex;
        }
        // Closing the owning connection retires both channels and automatically removes the
        // exclusive queue.
        try {
            if (connection != null && connection.isOpen()) {
                connection.close((int) confirmTimeout.toMillis());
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
