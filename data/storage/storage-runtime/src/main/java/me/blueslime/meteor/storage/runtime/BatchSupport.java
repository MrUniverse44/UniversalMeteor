package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;
import static me.blueslime.meteor.storage.api.StorageResult.Status.*;

/** Shared deterministic planner. Backends commit changes atomically using versioned native bulk. */
public final class BatchSupport {
    public static final long MAX_PAYLOAD_BYTES = 16L * 1024 * 1024;

    private BatchSupport() {}

    public record Change(
        StorageId id,
        StorageDocument old,
        StorageDocument next,
        long revision
    ) {}

    public record Plan(
        StorageBatch.Result result,
        List<Change> changes,
        long clock,
        long count
    ) {
        public Plan {
            changes = List.copyOf(changes);
        }
    }

    public static Plan plan(
        StorageBatch batch,
        Map<StorageId, StorageDocument> prior,
        long clock,
        long count,
        int capacity
    ) {
        if (clock < 0 || count < 0 || count > capacity) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Batch collection metadata invalid"
            );
        }
        var changes = new ArrayList<Change>();
        var results = new ArrayList<StorageResult<StorageDocument>>();
        long nextClock = clock, nextCount = count;
        for (int i = 0; i < batch.edits().size(); i++) {
            var edit = batch.edits().get(i);
            var old = prior.get(edit.id());
            if (old != null && old.revision() > clock) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Record revision exceeds batch clock"
                );
            }
            DataValue.ObjectValue value;
            if (edit instanceof StorageBatch.Insert insert) {
                if (old != null) {
                    return conflict(i, clock, count);
                }
                value = insert.value();
                nextCount++;
            } else if (edit instanceof StorageBatch.Replace replace) {
                if (old == null || old.revision() != replace.expectedRevision()) {
                    return conflict(i, clock, count);
                }
                value = replace.value();
                if (old.data().equals(value)) {
                    results.add(StorageResult.of(NO_CHANGE, old, old));
                    continue;
                }
            } else {
                var delete = (StorageBatch.Delete) edit;
                if (old == null || old.revision() != delete.expectedRevision()) {
                    return conflict(i, clock, count);
                }
                value = null;
                nextCount--;
            }
            try {
                nextClock = Math.incrementExact(nextClock);
            } catch (ArithmeticException ex) {
                throw new StorageException(
                    StorageException.Code.CAPACITY,
                    "Batch revision exhausted",
                    ex
                );
            }
            var next = value == null ? null : new StorageDocument(edit.id(), nextClock, value);
            changes.add(new Change(edit.id(), old, next, nextClock));
            results.add(StorageResult.of(APPLIED, old, next));
        }
        if (nextCount > capacity) {
            throw new StorageException(
                StorageException.Code.CAPACITY,
                "Batch exceeds document capacity"
            );
        }
        if (nextCount < 0) {
            throw new StorageException(
                StorageException.Code.CORRUPT_DATA,
                "Negative batch document count"
            );
        }
        return new Plan(StorageBatch.Result.committed(results), changes, nextClock, nextCount);
    }

    private static Plan conflict(int index, long clock, long count) {
        return new Plan(StorageBatch.Result.conflict(index), List.of(), clock, count);
    }
}
