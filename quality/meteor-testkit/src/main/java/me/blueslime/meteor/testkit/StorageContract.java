package me.blueslime.meteor.testkit;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/** Small reusable native engine fixture. Use fresh isolated collections only. */
public final class StorageContract {
    private StorageContract() {}

    public static void validate(DocumentStore a, DocumentStore b, DataValue.ObjectValue row) {
        var id = a.schema().validate(row);
        var inserted = a.insert(row);
        if (!inserted.applied()) {
            throw new AssertionError("Insert");
        }
        long rev = inserted.current().orElseThrow().revision();
        if (b.insert(row).status() != StorageResult.Status.CONFLICT
            || !b.find(id).orElseThrow().data().equals(row)) {
            throw new AssertionError("Cross-handle persistence");
        }
        if (b.upsert(row).status() != StorageResult.Status.NO_CHANGE) {
            throw new AssertionError("No change");
        }
        if (!b.delete(id, OptionalLong.of(rev)).applied()) {
            throw new AssertionError("Delete");
        }
        if (a.insert(row).current().orElseThrow().revision() <= rev
            || b.delete(id, OptionalLong.of(rev)).status() != StorageResult.Status.CONFLICT) {
            throw new AssertionError("Durable revision ABA");
        }
    }
}
