package me.blueslime.meteor.messaging.channels;

import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;

/**
 * Bounded local TTL/LRU cache. No thread or scheduled task per key. Expired entries are indexed.
 */
public final class ChannelCache<K, V> {
    public record PutResult<K, V>(
        Optional<V> previous,
        Optional<K> evicted
    ) {}

    private record Entry<K, V>(
        K key,
        V value,
        long deadline,
        long order,
        boolean expires
    ) {}

    private final LinkedHashMap<K, Entry<K, V>> entries = new LinkedHashMap<>(16, .75f, true);
    private final NavigableSet<Entry<K, V>> expiry = new TreeSet<>(
        (a, b) -> {
            int time = Long.compare(a.deadline - b.deadline, 0);
            return time != 0 ? time : Long.compare(a.order, b.order);
        }
    );
    private final int capacity;
    private final LongSupplier nano;
    private long order;

    public ChannelCache(int capacity) {
        this(capacity, System::nanoTime);
    }

    public ChannelCache(int capacity, LongSupplier clock) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Cache capacity");
        }
        this.capacity = capacity;
        nano = Objects.requireNonNull(clock);
    }

    public synchronized PutResult<K, V> put(K key, V value, Duration ttl) {
        Objects.requireNonNull(key);
        Objects.requireNonNull(value);
        Objects.requireNonNull(ttl);
        if (ttl.isNegative() || ttl.compareTo(Duration.ofDays(365)) > 0) {
            throw new IllegalArgumentException("Cache TTL");
        }
        long now = nano.getAsLong();
        sweep(now);
        var prior = entries.remove(key);
        if (prior != null && prior.expires) {
            expiry.remove(prior);
        }
        K evicted = null;
        if (entries.size() >= capacity) {
            var old = entries.pollFirstEntry().getValue();
            if (old.expires) {
                expiry.remove(old);
            }
            evicted = old.key;
        }
        var entry = new Entry<>(key, value, now + ttl.toNanos(), ++order, !ttl.isZero());
        entries.put(key, entry);
        if (entry.expires) {
            expiry.add(entry);
        }
        return new PutResult<>(
            Optional.ofNullable(prior).map(Entry::value),
            Optional.ofNullable(evicted)
        );
    }

    public synchronized Optional<V> get(K key) {
        sweep(nano.getAsLong());
        return Optional.ofNullable(entries.get(key)).map(Entry::value);
    }

    public synchronized Optional<V> remove(K key) {
        sweep(nano.getAsLong());
        var entry = entries.remove(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (entry.expires) {
            expiry.remove(entry);
        }
        return Optional.of(entry.value);
    }

    public synchronized boolean contains(K key) {
        return get(key).isPresent();
    }

    public synchronized int size() {
        sweep(nano.getAsLong());
        return entries.size();
    }

    public synchronized void sweep() {
        sweep(nano.getAsLong());
    }

    private void sweep(long now) {
        while (!expiry.isEmpty() && now - expiry.first().deadline >= 0) {
            var entry = expiry.pollFirst();
            entries.remove(entry.key, entry);
        }
    }

    public synchronized void clear() {
        entries.clear();
        expiry.clear();
    }
}
