package audit;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.storage.sqlite.SqliteStorage;

import java.time.Duration;
import java.util.*;

/** Measures indexed SQLite query and insertion performance using an isolated in-memory store. */
public final class StorageScaleProbe {
    public static void main(String[] args) throws Exception {
        int size = Integer.parseInt(args[0]);
        int samples = Integer.parseInt(args[1]);
        var id = StorageField.id(Codecs.STRING);
        var bucket = indexed(StorageField.required("bucket", Codecs.INT));
        var score = indexed(StorageField.required("score", Codecs.INT));
        var schema = new StorageSchema(
            NamespacedKey.parse("bench:scale"),
            1,
            id,
            List.of(bucket, score)
        );
        var limits = new StorageLimits(size + 100, 1000, 256, 32, 64, SerializationLimits.DEFAULT);
        try (var store = SqliteStorage.connect(
            "jdbc:sqlite:file:scale?mode=memory&cache=shared",
            null,
            null,
            schema,
            limits,
            1,
            Duration.ofSeconds(20)
        )) {
            long start = System.nanoTime();
            for (int i = 0; i < size; i++) {
                var row = DataValue.object(
                    Map.of(
                        "_id",
                        DataValue.string("id-" + i),
                        "bucket",
                        DataValue.number(i % 1000),
                        "score",
                        DataValue.number(i)
                    )
                );
                if (!store.insert(row).applied()) {
                    throw new AssertionError("insert " + i);
                }
            }
            System.out.printf(
                Locale.ROOT,
                "rows=%d insert_ms=%.3f%n",
                size,
                (System.nanoTime() - start) / 1e6
            );
            var query = StorageQuery.where(bucket.eq(17))
                .orderBy(score, StorageQuery.Direction.DESC)
                .page(20, 0);
            try {
                // Confirm the optimized path from public capability metadata rather than
                // assuming that a quick result must have used the native index.
                var plan = DocumentStore.class
                    .getMethod("queryPlan", StorageQuery.class)
                    .invoke(store, query);
                var countPlan = DocumentStore.class
                    .getMethod("countPlan", StoragePredicate.class)
                    .invoke(store, bucket.eq(17));
                if (!String.valueOf(plan).equals("NATIVE")
                    || !String.valueOf(countPlan).equals("NATIVE")) {
                    throw new AssertionError(
                        "Expected native plan, got " + plan + " / " + countPlan
                    );
                }
                System.out.println("plan=" + plan + " countPlan=" + countPlan);
            } catch (NoSuchMethodException priorVersion) {
                System.out.println("prior v4 API: no query-plan capability");
            }
            var expected = new ArrayList<String>();
            for (int i = size - 1; i >= 0 && expected.size() < 20; i--) {
                if (i % 1000 == 17) {
                    expected.add("id-" + i);
                }
            }
            long count = (size - 1 - 17) / 1000 + 1;
            for (int i = 0; i < 8; i++) {
                checkQuery(store, query, id, expected);
                checkCount(store, bucket, count);
            }
            long[] pageTimes = new long[samples], countTimes = new long[samples];
            for (int i = 0; i < samples; i++) {
                start = System.nanoTime();
                checkQuery(store, query, id, expected);
                pageTimes[i] = System.nanoTime() - start;
                start = System.nanoTime();
                checkCount(store, bucket, count);
                countTimes[i] = System.nanoTime() - start;
            }
            print("query", size, pageTimes);
            print("count", size, countTimes);
        }
    }

    @SuppressWarnings("unchecked")
    static <T> StorageField<T> indexed(StorageField<T> field) throws Exception {
        // Baseline has no index-selection API. Current version uses native indexes. Both
        // queries and payloads must otherwise be identical.
        try {
            return (StorageField<T>) field.getClass().getMethod("indexed").invoke(field);
        } catch (NoSuchMethodException legacy) {
            return field;
        }
    }

    static void checkQuery(
        DocumentStore store,
        StorageQuery q,
        StorageField<String> id,
        List<String> expected
    ) {
        var actual = store.query(q).items().stream().map(doc -> id.read(doc.data())).toList();
        if (!actual.equals(expected)) {
            throw new AssertionError(actual + " != " + expected);
        }
    }

    static void checkCount(DocumentStore store, StorageField<Integer> bucket, long expected) {
        long count = store.count(bucket.eq(17));
        if (count != expected) {
            throw new AssertionError(count + " != " + expected);
        }
    }

    static void print(String kind, int rows, long[] times) {
        Arrays.sort(times);
        System.out.printf(
            Locale.ROOT,
            "rows=%d operation=%s samples=%d p50_ms=%.6f p95_ms=%.6f p99_ms=%.6f%n",
            rows,
            kind,
            times.length,
            percentile(times, .50),
            percentile(times, .95),
            percentile(times, .99)
        );
    }

    static double percentile(long[] times, double p) {
        return times[Math.max(0, (int) Math.ceil(times.length * p) - 1)] / 1e6;
    }
}
