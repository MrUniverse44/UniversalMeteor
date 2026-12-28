package me.blueslime.meteor.messaging.channels;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import java.lang.invoke.*;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Optional owned registrations over borrowed buses. Subscriber failures propagate to durable
 * processing ACK policy.
 */
public final class ChannelRegistry implements AutoCloseable {
    private record Route(
        NamespacedKey key,
        int version
    ) {}

    private final Map<MessagingService, Object> buses = new IdentityHashMap<>();
    private final Map<Route, Binding<?>> bindings = new LinkedHashMap<>();
    private final int maxChannels, maxBuses;
    private boolean closed;

    private static final class Binding<T> {
        final MessageChannel<T> channel;
        final Consumer<ChannelEvent<T>> listener;
        final Map<MessagingService, MessageSubscription> subscriptions = new IdentityHashMap<>();

        Binding(MessageChannel<T> channel, Consumer<ChannelEvent<T>> listener) {
            this.channel = channel;
            this.listener = listener;
        }

        void attach(MessagingService bus) {
            subscriptions.put(bus, channel.subscribe(bus, listener));
        }
    }

    public ChannelRegistry(int maxChannels, int maxBuses) {
        if (maxChannels < 1 || maxBuses < 1) {
            throw new IllegalArgumentException("Registry limits");
        }
        this.maxChannels = maxChannels;
        this.maxBuses = maxBuses;
    }

    public synchronized AutoCloseable addMessenger(MessagingService bus) {
        Objects.requireNonNull(bus);
        checkOpen();
        if (buses.containsKey(bus) || buses.size() >= maxBuses) {
            throw new IllegalStateException("Messenger already registered or limit reached");
        }
        var attached = new ArrayList<Binding<?>>();
        try {
            for (var binding : bindings.values()) {
                binding.attach(bus);
                attached.add(binding);
            }
        } catch (RuntimeException | Error failure) {
            for (var binding : attached) {
                try {
                    binding.subscriptions.remove(bus).close();
                } catch (RuntimeException cleanup) {
                    failure.addSuppressed(cleanup);
                }
            }
            throw failure;
        }
        var token = new Object();
        buses.put(bus, token);
        return () -> removeMessenger(bus, token);
    }

    public void removeMessenger(MessagingService bus) {
        removeMessenger(bus, null);
    }

    private void removeMessenger(MessagingService bus, Object token) {
        List<MessageSubscription> removed = new ArrayList<>();
        synchronized (this) {
            var current = buses.get(bus);
            if (current == null || token != null && current != token) {
                return;
            }
            buses.remove(bus);
            for (var binding : bindings.values()) {
                var sub = binding.subscriptions.remove(bus);
                if (sub != null) {
                    removed.add(sub);
                }
            }
        }
        closeAll(removed);
    }

    public synchronized <T> AutoCloseable register(
        MessageChannel<T> channel,
        Consumer<ChannelEvent<T>> listener
    ) {
        Objects.requireNonNull(channel);
        Objects.requireNonNull(listener);
        checkOpen();
        var route = new Route(channel.topic().key(), channel.topic().version());
        if (bindings.containsKey(route) || bindings.size() >= maxChannels) {
            throw new IllegalStateException("Channel registered or limit reached");
        }
        var binding = new Binding<>(channel, listener);
        try {
            for (var bus : buses.keySet()) {
                binding.attach(bus);
            }
        } catch (RuntimeException | Error failure) {
            try {
                closeAll(binding.subscriptions.values());
            } catch (RuntimeException cleanup) {
                failure.addSuppressed(cleanup);
            }
            throw failure;
        }
        bindings.put(route, binding);
        return () -> unregister(route, binding);
    }

    /**
     * Annotated methods are validated and bound once, not scanned or reflectively resolved per
     * message.
     */
    public <T> AutoCloseable registerAnnotated(MessageChannel<T> channel, Object target) {
        Objects.requireNonNull(target);
        var handles = new ArrayList<MethodHandle>();
        var visited = new HashSet<String>();
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            var methods = type.getDeclaredMethods();
            Arrays.sort(methods, Comparator.comparing(Method::toGenericString));
            for (var method : methods) {
                var signature = method.getName() + Arrays.toString(method.getParameterTypes());
                if (!visited.add(signature) || !method.isAnnotationPresent(ChannelListener.class)) {
                    continue;
                }
                if (Modifier.isStatic(method.getModifiers())
                    || method.getReturnType() != void.class
                    || method.getParameterCount() != 1
                    || method.getParameterTypes()[0] != ChannelEvent.class) {
                    throw new IllegalArgumentException(
                        "ChannelListener must be an instance void method with one ChannelEvent: "
                            + method
                    );
                }
                try {
                    handles.add(
                        MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                            .unreflect(method)
                            .bindTo(target)
                            .asType(MethodType.methodType(void.class, ChannelEvent.class))
                    );
                } catch (IllegalAccessException e) {
                    throw new IllegalArgumentException(
                        "ChannelListener is inaccessible: " + method,
                        e
                    );
                }
            }
        }
        if (handles.isEmpty()) {
            throw new IllegalArgumentException("No ChannelListener members");
        }
        List<MethodHandle> bound = List.copyOf(handles);
        return register(
            channel,
            event -> {
                for (var handle : bound) {
                    try {
                        handle.invokeExact((ChannelEvent<?>) event);
                    } catch (RuntimeException | Error error) {
                        throw error;
                    } catch (Throwable error) {
                        throw new IllegalStateException("Channel listener failed", error);
                    }
                }
            }
        );
    }

    private void unregister(Route route, Binding<?> binding) {
        List<MessageSubscription> removed;
        synchronized (this) {
            if (!bindings.remove(route, binding)) {
                return;
            }
            removed = List.copyOf(binding.subscriptions.values());
            binding.subscriptions.clear();
        }
        closeAll(removed);
    }

    private void checkOpen() {
        if (closed) {
            throw new IllegalStateException("Channel registry closed");
        }
    }

    private static void closeAll(Collection<MessageSubscription> subscriptions) {
        RuntimeException failure = null;
        for (var sub : subscriptions) {
            try {
                sub.close();
            } catch (RuntimeException error) {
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

    @Override
    public void close() {
        List<MessageSubscription> removed = new ArrayList<>();
        synchronized (this) {
            if (closed) {
                return;
            }
            closed = true;
            for (var binding : bindings.values()) {
                removed.addAll(binding.subscriptions.values());
            }
            bindings.clear();
            buses.clear();
        }
        closeAll(removed);
    }
}
