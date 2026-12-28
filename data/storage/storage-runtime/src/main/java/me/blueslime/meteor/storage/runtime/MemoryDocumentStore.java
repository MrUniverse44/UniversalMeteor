package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import java.util.*;

/** Reference test/in-process engine. Data is not durable. */
public final class MemoryDocumentStore extends TransactionalDocumentStore {
    public MemoryDocumentStore(StorageSchema schema, StorageLimits limits) {
        super(schema, limits, List.of());
    }

    public MemoryDocumentStore(StorageSchema schema) {
        this(schema, StorageLimits.defaults());
    }

    @Override
    protected void persist(Map<StorageId, StorageDocument> candidate, long revision) {}
}
