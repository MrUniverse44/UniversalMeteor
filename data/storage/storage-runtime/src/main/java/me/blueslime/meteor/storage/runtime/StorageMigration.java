package me.blueslime.meteor.storage.runtime;

import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.serialization.api.DataValue;
import java.util.*;
import java.util.function.UnaryOperator;

/**
 * Explicit non-destructive copy between frozen stores. Old schemas can be mapped by a supplied
 * transform.
 */
public final class StorageMigration {
    public record Plan(
        StorageSchema destination,
        List<DataValue.ObjectValue> rows,
        List<StorageId> conflicts,
        int identical
    ) {
        public Plan {
            Objects.requireNonNull(destination);
            rows = List.copyOf(rows);
            conflicts = List.copyOf(conflicts);
            if (identical < 0) {
                throw new IllegalArgumentException("Invalid plan");
            }
        }
    }

    public record Report(
        int inserted,
        int identical,
        List<StorageId> conflicts
    ) {
        public Report {
            conflicts = List.copyOf(conflicts);
        }
    }

    private StorageMigration() {}

    /** Both stores must be quiesced from other writers. No writes performed by planning. */
    public static Plan plan(
        DocumentStore source,
        DocumentStore target,
        UnaryOperator<DataValue.ObjectValue> transform,
        int maxRows,
        int pageSize
    ) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(target);
        Objects.requireNonNull(transform);
        if (source == target || maxRows < 1 || pageSize < 1) {
            throw new IllegalArgumentException("Invalid migration plan");
        }
        var seen = new HashSet<StorageId>();
        var rows = new ArrayList<DataValue.ObjectValue>();
        var conflicts = new ArrayList<StorageId>();
        int identical = 0, offset = 0;
        long bytes = 0;
        for (;;) {
            var page = source.query(
                new StorageQuery(StoragePredicate.all(), List.of(), pageSize, offset)
            );
            for (var document : page.items()) {
                if (rows.size() >= maxRows) {
                    throw new StorageException(
                        StorageException.Code.CAPACITY,
                        "Migration row limit"
                    );
                }
                var mapped = Objects.requireNonNull(transform.apply(document.data()));
                var id = target.schema().validate(mapped);
                if (!seen.add(id)) {
                    throw new StorageException(
                        StorageException.Code.VALIDATION,
                        "Migration creates duplicate target ID"
                    );
                }
                String text = new me.blueslime.meteor.serialization.json.JsonFormat().encode(mapped);
                bytes = StorageEncoding.addScanBytes(bytes, text);
                rows.add(mapped);
                var old = target.find(id);
                if (old.isPresent()) {
                    if (old.get().data().equals(mapped)) {
                        identical++;
                    } else {
                        conflicts.add(id);
                    }
                }
            }
            if (page.nextOffset().isEmpty()) {
                break;
            }
            int next = page.nextOffset().getAsInt();
            if (next <= offset) {
                throw new StorageException(
                    StorageException.Code.CORRUPT_DATA,
                    "Invalid migration page"
                );
            }
            offset = next;
        }
        return new Plan(target.schema(), rows, conflicts, identical);
    }

    /**
     * Never overwrites a differing existing row, even if the destination changed after preflight.
     */
    public static Report copy(Plan plan, DocumentStore target) {
        if (!plan.destination().collection().equals(target.schema().collection())
            || plan.destination().version() != target.schema().version()) {
            throw new IllegalArgumentException("Destination schema mismatch");
        }
        if (!plan.conflicts().isEmpty()) {
            return new Report(0, plan.identical(), plan.conflicts());
        }
        int inserted = 0, identical = 0;
        var conflicts = new ArrayList<StorageId>();
        for (var row : plan.rows()) {
            var id = target.schema().validate(row);
            var result = target.insert(row);
            if (result.applied()) {
                inserted++;
            } else if (result.current().filter(d -> d.data().equals(row)).isPresent()) {
                identical++;
            } else {
                conflicts.add(id);
            }
        }
        return new Report(inserted, identical, conflicts);
    }
}
