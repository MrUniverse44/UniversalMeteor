package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.storage.api.*;

/**
 * A typed object/document bridge. Generated companions and explicit manual codecs share this
 * contract.
 */
public interface StorageCodec<T, I> {
    Class<T> type();

    StorageSchema schema();

    StorageField<I> identifier();

    DataValue.ObjectValue encode(T entity);

    T decode(DataValue.ObjectValue document);

    default StorageId id(I id) {
        return new StorageId(identifier().encode(id));
    }
}
