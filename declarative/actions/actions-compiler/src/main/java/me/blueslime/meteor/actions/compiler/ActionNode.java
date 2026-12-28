package me.blueslime.meteor.actions.compiler;

import java.util.*;

public record ActionNode(
    String type,
    Map<String, String> attributes,
    String payload
) {
    public ActionNode {
        if (!Objects.requireNonNull(type).matches("[a-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Invalid action name");
        }
        attributes = Map.copyOf(attributes);
        Objects.requireNonNull(payload);
    }

    public String required(String name) {
        var v = attributes.get(name);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("Missing attribute " + name);
        }
        return v;
    }

    public String get(String name, String fallback) {
        return attributes.getOrDefault(name, fallback);
    }

    public void only(String... accepted) {
        var names = Set.of(accepted);
        for (String key : attributes.keySet()) {
            if (!names.contains(key)) {
                throw new IllegalArgumentException("Unknown attribute " + key + " for " + type);
            }
        }
    }
}
