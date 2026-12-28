package me.blueslime.meteor.core.lifecycle;

import java.util.ArrayDeque;
import java.util.Set;

/** Single-threaded ownership stack. The coordinator owns the shared identity set. */
final class ResourceStack {
    record Entry(
        String name,
        AutoCloseable resource
    ) {}

    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private final Set<AutoCloseable> owned;

    ResourceStack(Set<AutoCloseable> owned) {
        this.owned = owned;
    }

    void push(String name, AutoCloseable resource) {
        if (!owned.add(resource)) {
            throw new IllegalArgumentException("Resource is already owned: " + name);
        }
        entries.push(new Entry(name, resource));
    }

    Entry poll() {
        return entries.poll();
    }

    void release(Entry entry) {
        owned.remove(entry.resource());
    }
}
