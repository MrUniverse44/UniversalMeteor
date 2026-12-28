package me.blueslime.meteor.platforms.api;

import java.util.*;

/** An immutable advertised set. No capability is inferred from a platform brand. */
public final class PlatformCapabilities {
    private final Map<CapabilityKey<?>, Object> entries;

    private PlatformCapabilities(Map<CapabilityKey<?>, Object> entries) {
        this.entries = Map.copyOf(entries);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static PlatformCapabilities empty() {
        return builder().build();
    }

    public Set<CapabilityKey<?>> keys() {
        return entries.keySet();
    }

    public <T> Optional<T> find(CapabilityKey<T> key) {
        Objects.requireNonNull(key);
        return Optional.ofNullable(key.type().cast(entries.get(key)));
    }

    public <T> T require(CapabilityKey<T> key) {
        return find(key)
            .orElseThrow(
                () -> new UnsupportedOperationException(
                    "Capability unavailable: " + key.id()
                )
            );
    }

    public static final class Builder {
        private final Map<CapabilityKey<?>, Object> entries = new LinkedHashMap<>();

        public <T> Builder add(CapabilityKey<T> key, T value) {
            Objects.requireNonNull(key);
            key.type().cast(Objects.requireNonNull(value));
            if (entries.keySet().stream().anyMatch(old -> old.id().equals(key.id()))) {
                throw new IllegalArgumentException("Duplicate capability id: " + key.id());
            }
            entries.put(key, value);
            return this;
        }

        public PlatformCapabilities build() {
            return new PlatformCapabilities(entries);
        }
    }
}
