package me.blueslime.meteor.messaging.valkey;

import me.blueslime.meteor.messaging.api.MessageTransport;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import io.valkey.BinaryJedisPubSub;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;

/** Native binary Pub/Sub with reconnect, best-effort publication and no offline backlog. */
public final class ValkeyTransport implements MessageTransport {
    private final ValkeyClient publisher, subscriber;
    private final byte[] channel;
    private final boolean owned;
    private final Duration timeout;
    private final CountDownLatch ready = new CountDownLatch(1);
    private volatile boolean stopping;
    private volatile BinaryJedisPubSub current;
    private volatile Receiver receiver;
    private Thread worker;

    public ValkeyTransport(
        ValkeyClient publisher,
        ValkeyClient subscriber,
        String namespace,
        Duration timeout
    ) {
        this(publisher, subscriber, namespace, timeout, false);
    }

    private ValkeyTransport(
        ValkeyClient publisher,
        ValkeyClient subscriber,
        String namespace,
        Duration timeout,
        boolean owned
    ) {
        this.publisher = Objects.requireNonNull(publisher);
        this.subscriber = Objects.requireNonNull(subscriber);
        if (publisher == subscriber) {
            throw new IllegalArgumentException("Dedicated subscriber client required");
        }
        if (!Objects.requireNonNull(namespace).matches("[A-Za-z0-9_.:-]{1,100}")
            || timeout.isZero()
            || timeout.isNegative()
            || timeout.compareTo(Duration.ofMinutes(2)) > 0) {
            throw new IllegalArgumentException("Invalid Valkey messaging namespace/timeout");
        }
        channel = (namespace + ":meteor:messages:v1").getBytes(StandardCharsets.UTF_8);
        this.timeout = timeout;
        this.owned = owned;
    }

    public static ValkeyTransport connect(
        ValkeyClient.Config config,
        String namespace,
        Duration timeout
    ) {
        var pub = ValkeyClient.connect(config);
        try {
            var sub = ValkeyClient.connect(
                new ValkeyClient.Config(
                    config.host(),
                    config.port(),
                    config.user(),
                    config.password(),
                    config.database(),
                    config.tls(),
                    1,
                    config.timeout()
                )
            );
            try {
                return new ValkeyTransport(pub, sub, namespace, timeout, true);
            } catch (RuntimeException e) {
                sub.close();
                throw e;
            }
        } catch (RuntimeException e) {
            pub.close();
            throw e;
        }
    }

    @Override
    public synchronized void start(Receiver receiver) throws Exception {
        if (worker != null || stopping) {
            throw new IllegalStateException("Valkey transport already started/closed");
        }
        this.receiver = Objects.requireNonNull(receiver);
        worker = Thread.ofVirtual()
            .name("meteor-valkey-sub")
            .inheritInheritableThreadLocals(false)
            .start(this::loop);
        if (!ready.await(timeout.toNanos(), TimeUnit.NANOSECONDS)) {
            throw new TimeoutException("Valkey subscription not confirmed");
        }
    }

    private void loop() {
        long backoff = 50;
        while (!stopping) {
            var listener = new BinaryJedisPubSub() {
                @Override
                public void onSubscribe(byte[] c, int n) {
                    ready.countDown();
                    if (stopping) {
                        unsubscribe();
                    }
                }

                @Override
                public void onMessage(byte[] c, byte[] value) {
                    var r = receiver;
                    if (!stopping && r != null) {
                        r.accept(value);
                    }
                }
            };
            current = listener;
            try {
                subscriber.execute(
                    j -> {
                        if (!stopping) {
                            j.subscribe(listener, channel);
                        }
                        return null;
                    }
                );
                backoff = 50;
            } catch (RuntimeException ignored) {
                /* broker reconnect. Volatile transport cannot replay missed messages */
            } finally {
                current = null;
            }
            if (!stopping) {
                try {
                    Thread.sleep(backoff);
                    backoff = Math.min(2000, backoff * 2);
                } catch (InterruptedException ex) {
                    if (stopping) {
                        break;
                    }
                }
            }
        }
    }

    @Override
    public Receipt publish(byte[] wire) {
        if (stopping || worker == null) {
            throw new IllegalStateException("Valkey transport unavailable");
        }
        long count = publisher.execute(j -> j.publish(channel, Objects.requireNonNull(wire)));
        return new Receipt(
            Publication.VOLATILE_ACCEPTED,
            count <= Integer.MAX_VALUE ? OptionalInt.of((int) count) : OptionalInt.empty()
        );
    }

    @Override
    public void close() throws Exception {
        Thread t;
        synchronized (this) {
            stopping = true;
            t = worker;
        }
        var sub = current;
        if (sub != null) {
            try {
                sub.unsubscribe();
            } catch (RuntimeException ignored) {}
        }
        if (t != null) {
            if (t == Thread.currentThread()) {
                throw new IllegalStateException("Cannot join subscriber thread");
            }
            t.interrupt();
            t.join(timeout.toMillis());
            if (t.isAlive()) {
                throw new IllegalStateException("Valkey subscription did not retire");
            }
        }
        receiver = null;
        if (owned) {
            subscriber.close();
            publisher.close();
        }
    }
}
