package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.api.ExtensionDescriptor;
import java.util.*;

/** Immutable plan. Both entrypoint cycles and JAR-level loader cycles are rejected. */
final class ExtensionGraph {
    final Map<NamespacedKey, Artifact> artifacts;
    final Map<NamespacedKey, Artifact> owner;
    final Map<NamespacedKey, ExtensionDescriptor> descriptors;
    final Map<NamespacedKey, Set<NamespacedKey>> edges;
    final Map<NamespacedKey, Set<NamespacedKey>> bindings;
    final List<NamespacedKey> order;
    final Map<NamespacedKey, List<NamespacedKey>> entryOrder;

    ExtensionGraph(Map<NamespacedKey, Artifact> active) {
        artifacts = Map.copyOf(active);
        var owners = new TreeMap<NamespacedKey, Artifact>();
        var specs = new TreeMap<NamespacedKey, ExtensionDescriptor>();
        for (var artifact : active.values()) {
            for (var desc : artifact.descriptors()) {
                if (owners.putIfAbsent(desc.id(), artifact) != null) {
                    throw new IllegalArgumentException("Duplicate extension id: " + desc.id());
                }
                specs.put(desc.id(), desc);
            }
        }
        descriptors = Map.copyOf(specs);
        owner = Map.copyOf(owners);
        var entry = new TreeMap<NamespacedKey, Set<NamespacedKey>>();
        var group = new TreeMap<NamespacedKey, Set<NamespacedKey>>();
        active.keySet().forEach(i -> group.put(i, new TreeSet<>()));
        for (var d : specs.values()) {
            var deps = new TreeSet<NamespacedKey>();
            for (var dep : d.dependencies()) {
                var provider = specs.get(dep.id());
                if (provider == null) {
                    if (dep.optional()) {
                        continue;
                    }
                    throw new IllegalArgumentException(
                        "Missing dependency " + dep.id() + " for " + d.id()
                    );
                }
                if (!dep.versions().contains(provider.identity().version())) {
                    throw new IllegalArgumentException(
                        "Incompatible dependency version " + dep.id() + " for " + d.id()
                    );
                }
                deps.add(dep.id());
                var consumerJar = owners.get(d.id()).id;
                var providerJar = owners.get(dep.id()).id;
                if (!consumerJar.equals(providerJar)) {
                    group.get(consumerJar).add(providerJar);
                }
            }
            entry.put(d.id(), Set.copyOf(deps));
        }
        edges = Map.copyOf(entry);
        group.replaceAll((id, deps) -> Set.copyOf(deps));
        bindings = Map.copyOf(group);
        Comparator<NamespacedKey> byEntry = Comparator.<NamespacedKey>comparingInt(i -> specs.get(i).priority())
            .reversed()
            .thenComparing(Comparator.naturalOrder());
        var entrySorted = sort(entry, byEntry, "entrypoint");
        var groupPriority = Comparator.<NamespacedKey>comparingInt(
            i -> active.get(i).descriptors().stream()
                .mapToInt(ExtensionDescriptor::priority)
                .max()
                .orElse(0)
        )
            .reversed()
            .thenComparing(Comparator.naturalOrder());
        order = sort(group, groupPriority, "artifact/classloader");
        var ordered = new HashMap<NamespacedKey, List<NamespacedKey>>();
        for (var id : active.keySet()) {
            ordered.put(id, entrySorted.stream().filter(i -> owners.get(i).id.equals(id)).toList());
        }
        entryOrder = Map.copyOf(ordered);
    }

    static List<NamespacedKey> sort(
        Map<NamespacedKey, Set<NamespacedKey>> edges,
        Comparator<NamespacedKey> comparator,
        String label
    ) {
        var degrees = new HashMap<NamespacedKey, Integer>();
        var consumers = new HashMap<NamespacedKey, List<NamespacedKey>>();
        edges.forEach(
            (id, dependencies) -> {
                degrees.put(id, dependencies.size());
                for (var dep : dependencies) {
                    if (!edges.containsKey(dep)) {
                        throw new IllegalArgumentException("Missing " + label + " node " + dep);
                    }
                    consumers.computeIfAbsent(dep, k -> new ArrayList<>()).add(id);
                }
            }
        );
        var ready = new PriorityQueue<>(comparator);
        degrees.forEach(
            (i, n) -> {
                if (n == 0) {
                    ready.add(i);
                }
            }
        );
        var result = new ArrayList<NamespacedKey>();
        while (!ready.isEmpty()) {
            var id = ready.remove();
            result.add(id);
            for (var consumer : consumers.getOrDefault(id, List.of())) {
                if (degrees.compute(consumer, (k, n) -> n - 1) == 0) {
                    ready.add(consumer);
                }
            }
        }
        if (result.size() != edges.size()) {
            var remaining = new TreeSet<>(edges.keySet());
            remaining.removeAll(result);
            throw new IllegalArgumentException("Cyclic " + label + " dependencies: " + remaining);
        }
        return List.copyOf(result);
    }

    static Set<NamespacedKey> consumers(
        Set<NamespacedKey> roots,
        Map<NamespacedKey, Set<NamespacedKey>> graph
    ) {
        var closure = new TreeSet<>(roots);
        boolean changed;
        do {
            changed = false;
            for (var e : graph.entrySet()) {
                if (!Collections.disjoint(e.getValue(), closure)) {
                    changed |= closure.add(e.getKey());
                }
            }
        } while (changed);
        return Set.copyOf(closure);
    }
}
