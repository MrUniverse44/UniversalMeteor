package me.blueslime.meteor.testkit;

import me.blueslime.meteor.messaging.api.MessageTransport;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.atomic.*;

/** Deterministic broker fixture with explicit fault injection, never a production transport. */
public final class InMemoryBroker implements AutoCloseable {
    private final Map<String, Endpoint> endpoints = new LinkedHashMap<>();
    private final Set<String> partitioned = new HashSet<>();
    private final AtomicInteger duplicate = new AtomicInteger(1), faults = new AtomicInteger();
    private boolean closed;

    public synchronized MessageTransport endpoint(String id) {
        if (closed || endpoints.containsKey(id)) {
            throw new IllegalArgumentException("Duplicate or closed endpoint");
        }
        var e = new Endpoint(id);
        endpoints.put(id, e);
        return e;
    }

    public void duplicateDeliveries(int copies) {
        if (copies < 1 || copies > 16) {
            throw new IllegalArgumentException("Copies");
        }
        duplicate.set(copies);
    }

    public void failNextPublications(int count) {
        if (count < 0) {
            throw new IllegalArgumentException("Count");
        }
        faults.set(count);
    }

    public synchronized void partition(String endpoint, boolean offline) {
        if (offline) {
            partitioned.add(endpoint);
        } else {
            partitioned.remove(endpoint);
        }
    }

    private final class Endpoint implements MessageTransport {
        final String id;
        volatile Receiver receiver;
        volatile boolean stopped;

        Endpoint(String id) {
            this.id = id;
        }

        @Override
        public void start(Receiver receiver) {
            if (stopped || this.receiver != null) {
                throw new IllegalStateException("Endpoint closed/started");
            }
            this.receiver = Objects.requireNonNull(receiver);
        }

        @Override
        public Receipt publish(byte[] wire) throws IOException {
            if (stopped || receiver == null) {
                throw new IOException("Endpoint closed");
            }
            if (faults.getAndUpdate(i -> Math.max(0, i - 1)) > 0) {
                throw new IOException("Injected send failure");
            }
            List<Endpoint> peers;
            synchronized (InMemoryBroker.this) {
                if (closed || partitioned.contains(id)) {
                    throw new IOException("Partitioned sender");
                }
                peers = endpoints.values().stream()
                    .filter(
                        e -> !partitioned.contains(e.id)
                            && !e.stopped
                            && e.receiver != null
                    )
                    .toList();
            }
            for (var peer : peers) {
                for (int i = 0; i < duplicate.get(); i++) {
                    var sink = peer.receiver;
                    if (sink != null && !peer.stopped) {
                        sink.accept(wire.clone());
                    }
                }
            }
            return new Receipt(Publication.VOLATILE_ACCEPTED, OptionalInt.of(peers.size()));
        }

        @Override
        public void close() {
            stopped = true;
            receiver = null;
            synchronized (InMemoryBroker.this) {
                endpoints.remove(id, this);
            }
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        for (var e : List.copyOf(endpoints.values())) {
            e.close();
        }
        endpoints.clear();
    }
}
