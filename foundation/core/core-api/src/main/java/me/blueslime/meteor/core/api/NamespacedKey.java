package me.blueslime.meteor.core.api;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Platform-independent, case-sensitive identity in namespace:path form. Neither conversion nor
 * implicit namespaces are applied to existing identifiers.
 */
public record NamespacedKey(
    String namespace,
    String path
) implements Comparable<NamespacedKey> {
    private static final Pattern NAMESPACE = Pattern.compile("[a-z0-9][a-z0-9._-]*");
    private static final Pattern SEGMENT = Pattern.compile("[a-z0-9][a-z0-9._-]*");

    public NamespacedKey {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(path, "path");
        if (!NAMESPACE.matcher(namespace).matches()) {
            throw new IllegalArgumentException("Invalid namespace: " + namespace);
        }
        for (String segment : path.split("/", -1)) {
            if (!SEGMENT.matcher(segment).matches()) {
                throw new IllegalArgumentException("Invalid key path: " + path);
            }
        }
    }

    public static NamespacedKey of(String namespace, String path) {
        return new NamespacedKey(namespace, path);
    }

    /** Parse an explicit namespace:path. Missing or additional separators are invalid. */
    public static NamespacedKey parse(String text) {
        Objects.requireNonNull(text, "text");
        int separator = text.indexOf(':');
        if (separator < 1 || separator != text.lastIndexOf(':')) {
            throw new IllegalArgumentException("Expected namespace:path: " + text);
        }
        return of(text.substring(0, separator), text.substring(separator + 1));
    }

    /**
     * Appends one validated path segment without changing the namespace.
     *
     * <p>Example: {@code NamespacedKey.parse("demo:storage").child("accounts")}
     * produces {@code demo:storage/accounts}.
     */
    public NamespacedKey child(String segment) {
        Objects.requireNonNull(segment, "segment");
        if (!SEGMENT.matcher(segment).matches()) {
            throw new IllegalArgumentException("Invalid child segment: " + segment);
        }
        return of(namespace, path + "/" + segment);
    }

    @Override
    public String toString() {
        return namespace + ":" + path;
    }

    @Override
    public int compareTo(NamespacedKey other) {
        Objects.requireNonNull(other, "other");
        int namespaceOrder = namespace.compareTo(other.namespace);
        return namespaceOrder != 0 ? namespaceOrder : path.compareTo(other.path);
    }
}
