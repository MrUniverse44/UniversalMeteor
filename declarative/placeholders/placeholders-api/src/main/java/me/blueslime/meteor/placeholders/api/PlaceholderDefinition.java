package me.blueslime.meteor.placeholders.api;

import java.time.Duration;
import java.util.*;

public record PlaceholderDefinition(
    String id,
    Scope scope,
    Affinity affinity,
    Duration ttl,
    Duration staleFor,
    String fallback,
    Provider provider
) {
    public enum Scope {
        STATIC,
        PLAYER,
        SERVER,
        NETWORK,
        CONTEXT
    }

    public enum Affinity {
        CALLER,
        ASYNC
    }

    @FunctionalInterface
    public interface Provider {
        String resolve(PlaceholderContext context) throws Exception;
    }

    public PlaceholderDefinition {
        if (!Objects.requireNonNull(id).matches("[a-z0-9_][a-z0-9_.:-]{0,127}")) {
            throw new IllegalArgumentException("Invalid placeholder ID");
        }
        Objects.requireNonNull(scope);
        Objects.requireNonNull(affinity);
        Objects.requireNonNull(ttl);
        Objects.requireNonNull(staleFor);
        Objects.requireNonNull(fallback);
        Objects.requireNonNull(provider);
        if (ttl.isNegative()
            || staleFor.isNegative()
            || ttl.isZero()
            || ttl.plus(staleFor).compareTo(Duration.ofDays(30)) > 0
            || fallback.length() > 16384) {
            throw new IllegalArgumentException("Invalid cache policy");
        }
    }
}
