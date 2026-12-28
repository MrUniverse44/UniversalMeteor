package me.blueslime.meteor.container.runtime;

import me.blueslime.meteor.container.api.ServiceBinding;
import me.blueslime.meteor.container.api.ServiceKey;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Copy-on-write hash table for the read-mostly registry. A modification copies the directory and
 * only the touched buckets, rather than rebuilding every binding and hash-map entry. Readers need
 * neither a lock nor an optimistic retry. Snapshots are immutable generations. The directory is
 * resized geometrically to retain short bucket scans.
 */
final class BindingTable {
    private static final int INITIAL_BUCKETS = 4;
    private static final int LOAD_PER_BUCKET = 4;
    private static final ServiceBinding<?>[] EMPTY_BUCKET = new ServiceBinding<?>[0];
    static final BindingTable EMPTY = new BindingTable(new ServiceBinding<?>[INITIAL_BUCKETS][], 0);

    private final ServiceBinding<?>[][] buckets;
    private final int size;
    private volatile Map<ServiceKey<?>, ServiceBinding<?>> snapshot;

    private BindingTable(ServiceBinding<?>[][] buckets, int size) {
        this.buckets = buckets;
        this.size = size;
    }

    private static int index(ServiceKey<?> key, int length) {
        int hash = key.hashCode();
        return (hash ^ (hash >>> 16)) & (length - 1);
    }

    ServiceBinding<?> get(ServiceKey<?> key) {
        var bucket = buckets[index(key, buckets.length)];
        if (bucket != null) {
            for (var binding : bucket) {
                if (binding.key() == key || binding.key().equals(key)) {
                    return binding;
                }
            }
        }
        return null;
    }

    Editor edit() {
        return new Editor(this);
    }

    Map<ServiceKey<?>, ServiceBinding<?>> snapshot() {
        var current = snapshot;
        if (current == null) {
            synchronized (this) {
                current = snapshot;
                if (current == null) {
                    var map = HashMap.<ServiceKey<?>, ServiceBinding<?>>newHashMap(size);
                    for (var bucket : buckets) {
                        if (bucket != null) {
                            for (var binding : bucket) {
                                map.put(binding.key(), binding);
                            }
                        }
                    }
                    snapshot = current = Map.copyOf(map);
                }
            }
        }
        return current;
    }

    /** Mutated only under the container's writer lock, never published itself. */
    static final class Editor {
        private final BindingTable previous;
        private ServiceBinding<?>[][] directory;
        private int size;
        private boolean changed;

        Editor(BindingTable previous) {
            this.previous = previous;
            this.directory = previous.buckets;
            this.size = previous.size;
        }

        private void begin() {
            if (!changed) {
                directory = directory.clone();
                changed = true;
            }
        }

        void put(ServiceBinding<?> binding) {
            int index = index(binding.key(), directory.length);
            var bucket = directory[index];
            if (bucket != null) {
                for (int i = 0; i < bucket.length; i++) {
                    if (bucket[i].key() == binding.key() || bucket[i].key().equals(binding.key())) {
                        begin();
                        var copy = bucket.clone();
                        copy[i] = binding;
                        directory[index] = copy;
                        return;
                    }
                }
            }
            begin();
            var data = bucket == null ? EMPTY_BUCKET : bucket;
            var copy = Arrays.copyOf(data, data.length + 1);
            copy[data.length] = binding;
            directory[index] = copy;
            size++;
            if (size / directory.length >= LOAD_PER_BUCKET && directory.length < (1 << 24)) {
                rehash(directory.length << 1);
            }
        }

        boolean remove(ServiceKey<?> key, ServiceBinding<?> expected) {
            int index = index(key, directory.length);
            var bucket = directory[index];
            if (bucket == null) {
                return false;
            }
            for (int i = 0; i < bucket.length; i++) {
                var binding = bucket[i];
                if ((binding.key() == key || binding.key().equals(key))
                    && (expected == null || expected == binding)) {
                    begin();
                    directory[index] = omit(bucket, i);
                    size--;
                    return true;
                }
            }
            return false;
        }

        int removeMatching(Predicate<ServiceBinding<?>> filter) {
            int removed = 0;
            for (int i = 0; i < directory.length; i++) {
                var bucket = directory[i];
                if (bucket == null) {
                    continue;
                }
                int remaining = bucket.length;
                ServiceBinding<?>[] kept = null;
                for (int j = 0; j < bucket.length; j++) {
                    if (filter.test(bucket[j])) {
                        if (kept == null) {
                            kept = bucket.clone();
                        }
                        remaining--;
                        kept[j] = null;
                    }
                }
                if (kept == null) {
                    continue;
                }
                begin();
                if (remaining == 0) {
                    directory[i] = null;
                } else {
                    var compact = new ServiceBinding<?>[remaining];
                    int j = 0;
                    for (var b : kept) {
                        if (b != null) {
                            compact[j++] = b;
                        }
                    }
                    directory[i] = compact;
                }
                removed += bucket.length - remaining;
            }
            size -= removed;
            return removed;
        }

        private static ServiceBinding<?>[] omit(ServiceBinding<?>[] bucket, int i) {
            if (bucket.length == 1) {
                return null;
            }
            var result = Arrays.copyOf(bucket, bucket.length - 1);
            System.arraycopy(bucket, i + 1, result, i, result.length - i);
            return result;
        }

        private void rehash(int length) {
            var next = new ServiceBinding<?>[length][];
            int[] counts = new int[length];
            for (var bucket : directory) {
                if (bucket != null) {
                    for (var binding : bucket) {
                        counts[index(binding.key(), length)]++;
                    }
                }
            }
            for (int i = 0; i < length; i++) {
                if (counts[i] != 0) {
                    next[i] = new ServiceBinding<?>[counts[i]];
                }
            }
            for (var bucket : directory) {
                if (bucket != null) {
                    for (var binding : bucket) {
                        int index = index(binding.key(), length);
                        next[index][--counts[index]] = binding;
                    }
                }
            }
            directory = next;
        }

        BindingTable finish() {
            if (!changed) {
                return previous;
            }
            if (size == 0) {
                return EMPTY;
            }
            int length = directory.length;
            while (length > INITIAL_BUCKETS && size < length / 2) {
                length >>= 1;
            }
            if (length != directory.length) {
                rehash(length);
            }
            return new BindingTable(directory, size);
        }
    }
}
