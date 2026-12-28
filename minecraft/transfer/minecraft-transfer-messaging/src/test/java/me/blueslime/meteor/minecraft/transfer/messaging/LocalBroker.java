package me.blueslime.meteor.minecraft.transfer.messaging;

import me.blueslime.meteor.messaging.api.MessageTransport;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

final class LocalBroker implements AutoCloseable {
    private final Map<String, Endpoint> endpoints = new ConcurrentHashMap<>();

    MessageTransport endpoint(String name) {
        var e = new Endpoint(name);
        if (endpoints.putIfAbsent(name, e) != null) {
            throw new IllegalStateException("Duplicate endpoint");
        }
        return e;
    }

    private final class Endpoint implements MessageTransport {
        final String name;
        volatile Receiver receiver;

        Endpoint(String name) {
            this.name = name;
        }

        public void start(Receiver receiver) {
            this.receiver = Objects.requireNonNull(receiver);
        }

        public Receipt publish(byte[] wire) {
            int count = 0;
            for (var endpoint : endpoints.values()) {
                var r = endpoint.receiver;
                if (r != null && r.accept(wire)) {
                    count++;
                }
            }
            return new Receipt(Publication.VOLATILE_ACCEPTED, OptionalInt.of(count));
        }

        public void close() {
            receiver = null;
            endpoints.remove(name, this);
        }
    }

    public void close() {
        endpoints.values().forEach(Endpoint::close);
    }
}
