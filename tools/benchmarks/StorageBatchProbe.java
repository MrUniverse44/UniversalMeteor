package audit;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.storage.sqlite.SqliteStorage;
import java.time.Duration;
import java.util.*;

/**
 * Identical indexed SQLite schema, documents and verification, one-by-one vs bounded atomic batch.
 */
public final class StorageBatchProbe {
    public static void main(String[] args) {
        int rows = Integer.parseInt(args[0]), rounds = Integer.parseInt(args[1]);
        if (rows < 1 || rows > 100_000 || rounds < 1 || rounds > 10) {
            throw new IllegalArgumentException("Probe bounds");
        }
        var data = new ArrayList<DataValue.ObjectValue>(rows);
        for (int i = 0; i < rows; i++) {
            data.add(
                DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("id-" + i),
                        "bucket",
                        DataValue.number(i % 1000),
                        "score",
                        DataValue.number(i),
                        "alias",
                        DataValue.string("Alias-" + i)
                    )
                )
            );
        }
        var schema = new StorageSchema(
            NamespacedKey.parse("bench:bulk"),
            1,
            StorageField.id(Codecs.STRING),
            List.of(
                StorageField.required("bucket", Codecs.INT).indexed(),
                StorageField.required("score", Codecs.INT).indexed(),
                StorageField.required("alias", Codecs.STRING).uniqueAlias()
            )
        );
        var limits = new StorageLimits(rows + 100, 1000, 256, 32, 64, SerializationLimits.DEFAULT);
        run(data.subList(0, Math.min(1000, rows)), schema, limits, false);
        run(data.subList(0, Math.min(1000, rows)), schema, limits, true);
        double[] single = new double[rounds], batch = new double[rounds];
        for (int i = 0; i < rounds; i++) {
            if (i % 2 == 0) {
                single[i] = run(data, schema, limits, false);
                batch[i] = run(data, schema, limits, true);
            } else {
                batch[i] = run(data, schema, limits, true);
                single[i] = run(data, schema, limits, false);
            }
            System.out.printf(
                Locale.ROOT,
                "rows=%d round=%d single_ms=%.3f batch_ms=%.3f%n",
                rows,
                i + 1,
                single[i],
                batch[i]
            );
        }
        Arrays.sort(single);
        Arrays.sort(batch);
        System.out.printf(
            Locale.ROOT,
            "median_single_ms=%.3f median_batch_ms=%.3f speedup=%.2fx%n",
            single[rounds / 2],
            batch[rounds / 2],
            single[rounds / 2] / batch[rounds / 2]
        );
    }

    private static double run(
        List<DataValue.ObjectValue> data,
        StorageSchema schema,
        StorageLimits limits,
        boolean bulk
    ) {
        try (var store = SqliteStorage.connect(
            "jdbc:sqlite:file:batch-probe?mode=memory&cache=shared",
            null,
            null,
            schema,
            limits,
            1,
            Duration.ofSeconds(20)
        )) {
            if (!store.supportsAtomicBatch()) {
                throw new AssertionError("SQLite requires atomic batch");
            }
            long begin = System.nanoTime();
            if (bulk) {
                for (int base = 0; base < data.size(); base += StorageBatch.MAX_EDITS) {
                    var edits = new ArrayList<StorageBatch.Edit>();
                    for (int j = base; j < Math.min(data.size(), base + StorageBatch.MAX_EDITS); j++) {
                        edits.add(new StorageBatch.Insert(data.get(j)));
                    }
                    var result = store.batch(new StorageBatch(edits));
                    if (!result.committed() || result.items().size() != edits.size()) {
                        throw new AssertionError("incomplete batch");
                    }
                }
            } else {
                for (var row : data) {
                    if (!store.insert(row).applied()) {
                        throw new AssertionError("insert failure");
                    }
                }
            }
            double elapsed = (System.nanoTime() - begin) / 1e6;
            if (store.count(StoragePredicate.all()) != data.size()) {
                throw new AssertionError("count mismatch");
            }
            if (!store.find(StorageId.of("id-" + (data.size() - 1)))
                .orElseThrow()
                .data()
                .equals(data.getLast())) {
                throw new AssertionError("payload mismatch");
            }
            return elapsed;
        }
    }
}
