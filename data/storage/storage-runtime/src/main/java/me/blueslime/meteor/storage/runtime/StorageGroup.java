package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.StorageCodec;
import java.util.*;

/** Transaction views for explicitly enlisted stores. Thread-bound and invalidated on completion. */
public final class StorageGroup {
    private final Map<DocumentStore, DocumentStore> views;

    StorageGroup(Map<DocumentStore, DocumentStore> views) {
        this.views = new IdentityHashMap<>(views);
    }

    public DocumentStore view(DocumentStore original) {
        var view = views.get(Objects.requireNonNull(original));
        if (view == null) {
            throw new IllegalArgumentException("Store is not enlisted");
        }
        return view;
    }

    public <T, I> StorageTransaction<T, I> typed(DocumentStore original, StorageCodec<T, I> codec) {
        var view = view(original);
        if (view.schema() != codec.schema()) {
            throw new IllegalArgumentException("Use exact enlisted schema codec");
        }
        return new StorageTransaction<>(codec, view);
    }
}
