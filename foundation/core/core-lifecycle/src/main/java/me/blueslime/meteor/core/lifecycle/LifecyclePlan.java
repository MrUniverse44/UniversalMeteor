package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;

/** Validated immutable dependency graph. All callbacks are still untouched at this point. */
final class LifecyclePlan {
    private LifecyclePlan() {}

    static List<LifecycleComponent> order(Collection<LifecycleComponent> components) {
        var byId = new TreeMap<NamespacedKey, LifecycleComponent>();
        for (var component : components) {
            Objects.requireNonNull(component, "component");
            if (byId.putIfAbsent(component.id(), component) != null) {
                throw new IllegalArgumentException(
                    "Duplicate lifecycle component: " + component.id()
                );
            }
        }
        var dependents = new HashMap<NamespacedKey, List<NamespacedKey>>();
        var degrees = new HashMap<NamespacedKey, Integer>();
        for (var component : byId.values()) {
            degrees.put(component.id(), component.dependencies().size());
            for (var dependency : new TreeSet<>(component.dependencies())) {
                if (!byId.containsKey(dependency)) {
                    throw new IllegalArgumentException(
                        "Missing dependency " + dependency + " required by " + component.id()
                    );
                }
                dependents
                    .computeIfAbsent(dependency, key -> new ArrayList<>())
                    .add(component.id());
            }
        }
        var ready = new PriorityQueue<NamespacedKey>();
        degrees.forEach(
            (id, degree) -> {
                if (degree == 0) {
                    ready.add(id);
                }
            }
        );
        var order = new ArrayList<LifecycleComponent>(byId.size());
        while (!ready.isEmpty()) {
            var id = ready.remove();
            order.add(byId.get(id));
            for (var dependent : dependents.getOrDefault(id, List.of())) {
                if (degrees.compute(dependent, (k, n) -> n - 1) == 0) {
                    ready.add(dependent);
                }
            }
        }
        if (order.size() != byId.size()) {
            // The remaining subgraph includes a cycle plus any dependents blocked by it.
            var blocked = new TreeSet<NamespacedKey>();
            degrees.forEach(
                (id, degree) -> {
                    if (degree > 0) {
                        blocked.add(id);
                    }
                }
            );
            // Walk one remaining prerequisite per node to find an actual cycle without recursion.
            var walk = new ArrayList<NamespacedKey>();
            var positions = new HashMap<NamespacedKey, Integer>();
            var cursor = blocked.first();
            while (!positions.containsKey(cursor)) {
                positions.put(cursor, walk.size());
                walk.add(cursor);
                cursor = byId.get(cursor).dependencies().stream()
                    .filter(blocked::contains)
                    .min(Comparator.naturalOrder())
                    .orElseThrow();
            }
            var cycle = new ArrayList<>(walk.subList(positions.get(cursor), walk.size()));
            cycle.add(cursor);
            throw new IllegalArgumentException(
                "Lifecycle dependency cycle: " + cycle + "; blocked: " + blocked
            );
        }
        return List.copyOf(order);
    }
}
