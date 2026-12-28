package me.blueslime.meteor.storage.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;

/**
 * Atomic, bounded bulk write for distinct identities. Replace/delete require exact revision. No
 * partial result on a CAS conflict. Caller can reconcile/replan.
 */
public record StorageBatch(
    List<Edit> edits
) {
    public static final int MAX_EDITS = 128;

    public StorageBatch {
        edits = List.copyOf(edits);
        if (edits.isEmpty() || edits.size() > MAX_EDITS) {
            throw new IllegalArgumentException("Batch requires 1..128 edits");
        }
        var ids = new HashSet<StorageId>();
        for (var e : edits) {
            if (!ids.add(e.id())) {
                throw new IllegalArgumentException("Duplicate identity in batch");
            }
        }
    }

    public sealed interface Edit permits Insert, Replace, Delete {
        StorageId id();
    }

    public record Insert(
        DataValue.ObjectValue value
    ) implements Edit {
        public Insert {
            identity(value);
        }

        public StorageId id() {
            return identity(value);
        }
    }

    public record Replace(
        DataValue.ObjectValue value,
        long expectedRevision
    ) implements Edit {
        public Replace {
            identity(value);
            if (expectedRevision < 1) {
                throw new IllegalArgumentException("Expected revision");
            }
        }

        public StorageId id() {
            return identity(value);
        }
    }

    public record Delete(
        StorageId id,
        long expectedRevision
    ) implements Edit {
        public Delete {
            Objects.requireNonNull(id);
            if (expectedRevision < 1) {
                throw new IllegalArgumentException("Expected revision");
            }
        }
    }

    private static StorageId identity(DataValue.ObjectValue value) {
        return new StorageId(Objects.requireNonNull(value).get("_id").orElseThrow());
    }

    public record Result(
        boolean committed,
        List<StorageResult<StorageDocument>> items,
        OptionalInt conflictIndex
    ) {
        public Result {
            items = List.copyOf(items);
            Objects.requireNonNull(conflictIndex);
            if (committed == conflictIndex.isPresent()
                || !committed && !items.isEmpty()
                || conflictIndex.isPresent() && conflictIndex.getAsInt() < 0) {
                throw new IllegalArgumentException("Invalid batch result");
            }
        }

        public static Result conflict(int index) {
            return new Result(false, List.of(), OptionalInt.of(index));
        }

        public static Result committed(List<StorageResult<StorageDocument>> items) {
            return new Result(true, items, OptionalInt.empty());
        }
    }
}
