package me.blueslime.meteor.placeholders.api;

import java.util.*;

/** A non-blocking, cache-only view, safe during status ping. */
@FunctionalInterface
public interface PlaceholderLookup {
    Optional<String> cached(String id, PlaceholderContext context);
}
