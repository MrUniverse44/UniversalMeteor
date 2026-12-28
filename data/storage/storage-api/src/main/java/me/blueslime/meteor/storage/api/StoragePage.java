package me.blueslime.meteor.storage.api;

import java.util.*;

/**
 * Empty results are valid only for successful queries. More is an offset-page hint, not a
 * transaction snapshot.
 */
public record StoragePage<T>(
    List<T> items,
    OptionalInt nextOffset,
    Optional<StorageCursor> nextCursor
) {
    public StoragePage(List<T> items, OptionalInt nextOffset) {
        this(items, nextOffset, Optional.empty());
    }

    public StoragePage {
        items = List.copyOf(items);
        Objects.requireNonNull(nextOffset);
        Objects.requireNonNull(nextCursor);
        if (nextCursor.isPresent() && nextOffset.isEmpty()) {
            throw new IllegalArgumentException("Cursor without further page");
        }
    }
}
