package me.blueslime.meteor.storage.migration;

import me.blueslime.meteor.storage.api.*;
import java.util.*;
import java.io.IOException;

/**
 * Bound to the exact target store instance. Explicit insert-only application against an EMPTY,
 * dedicated staging collection. Caller must quiesce other writers and retain an external backup. No
 * rollback token is accepted from a different target or a later process.
 */
public final class MigrationExecution {
    public record Receipt(
        String planFingerprint,
        List<StorageDocument> inserted,
        Optional<StorageId> uncertainId,
        Optional<String> failure
    ) {
        public Receipt {
            inserted = List.copyOf(inserted);
            Objects.requireNonNull(uncertainId);
            Objects.requireNonNull(failure);
        }

        public boolean complete() {
            return failure.isEmpty();
        }
    }

    public record Rollback(
        List<StorageId> removed,
        List<StorageId> retained
    ) {
        public Rollback {
            removed = List.copyOf(removed);
            retained = List.copyOf(retained);
        }
    }

    private final DocumentStore target;
    private final MigrationPlan plan;
    private Receipt receipt;

    public MigrationExecution(MigrationPlan plan, DocumentStore target) {
        this.plan = Objects.requireNonNull(plan);
        this.target = Objects.requireNonNull(target);
        verifySchema();
    }

    private void verifySchema() {
        if (!target.schema().collection().equals(plan.collection())
            || target.schema().version() != plan.schemaVersion()) {
            throw new IllegalArgumentException("Target schema identity mismatch");
        }
        for (var row : plan.entries()) {
            if (!target.schema().validate(row.data()).equals(row.id())) {
                throw new IllegalArgumentException("Target schema rejects planned identity");
            }
        }
    }

    /** Read-only target validation. Can be repeated before explicit execution. */
    public synchronized void preflight() {
        verifySchema();
        if (target.count(StoragePredicate.all()) != 0) {
            throw new IllegalStateException("Migration requires an empty staging collection");
        }
    }

    public synchronized Receipt apply() {
        return apply(null);
    }

    /** Optional durable intent/ack journal. An I/O failure stops application without replay. */
    public synchronized Receipt apply(MigrationJournal journal) {
        if (receipt != null) {
            throw new IllegalStateException("Migration execution is one-shot");
        }
        if (journal != null) {
            journal.attach(plan);
        }
        var inserted = new ArrayList<StorageDocument>();
        StorageId attempting = null;
        try {
            preflight();
            for (var row : plan.entries()) {
                if (journal != null) {
                    journal.intent(row);
                }
                attempting = row.id();
                var result = target.insert(row.data());
                if (!result.applied()) {
                    attempting = null;
                    if (journal != null) {
                        journal.rejected(row.id(), result.status().name());
                    }
                    return receipt = new Receipt(
                        plan.fingerprint(),
                        inserted,
                        Optional.empty(),
                        Optional.of("Target insert " + result.status())
                    );
                }
                var saved = result.current().orElseThrow();
                if (!saved.id().equals(row.id()) || !saved.data().equals(row.data())) {
                    throw new IllegalStateException("Target returned an unexpected document");
                }
                inserted.add(saved);
                attempting = null;
                if (journal != null) {
                    journal.acknowledged(saved);
                }
            }
            if (journal != null) {
                journal.completed();
            }
            return receipt = new Receipt(plan.fingerprint(), inserted, Optional.empty(), Optional.empty());
        } catch (RuntimeException | IOException e) {
            // Unknown outcome may have committed BEFORE the exception. Never adopt/delete that row
            // automatically.
            return receipt = new Receipt(
                plan.fingerprint(),
                inserted,
                Optional.ofNullable(attempting),
                Optional.of(e.getClass().getSimpleName())
            );
        }
    }

    /**
     * Conditional compensation of exactly acknowledged rows, not an ACID transaction or
     * cross-process receipt.
     */
    public synchronized Rollback rollback() {
        if (receipt == null) {
            throw new IllegalStateException("Nothing applied");
        }
        verifySchema();
        var removed = new ArrayList<StorageId>();
        var retained = new ArrayList<StorageId>();
        for (var row : receipt.inserted().reversed()) {
            try {
                if (target.find(row.id()).filter(row::equals).isPresent()
                    && target.delete(row.id(), OptionalLong.of(row.revision())).applied()) {
                    removed.add(row.id());
                } else {
                    retained.add(row.id());
                }
            } catch (RuntimeException e) {
                retained.add(row.id());
            }
        }
        receipt.uncertainId().ifPresent(retained::add);
        return new Rollback(removed, retained);
    }
}
