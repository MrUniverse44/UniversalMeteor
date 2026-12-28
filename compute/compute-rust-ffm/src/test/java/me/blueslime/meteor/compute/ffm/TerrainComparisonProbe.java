package me.blueslime.meteor.compute.ffm;

import me.blueslime.meteor.compute.api.*;
import me.blueslime.meteor.compute.java.JavaTerrainComputer;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Local comparison probe: end-to-end request transfer and result allocation, not JMH. Run using
 * Java25 classpath including test classes and the three compute module classes.
 */
public final class TerrainComparisonProbe {
    private static volatile long sink;

    private TerrainComparisonProbe() {}

    public static void main(String[] args) {
        if (args.length != 2) {
            throw new IllegalArgumentException("Expected native library path and trusted SHA-256");
        }
        var loaded = RustTerrainComputer.tryLoad(Path.of(args[0]), args[1]);
        try (var nativeEngine = loaded.engine()
            .orElseThrow(() -> new IllegalStateException(loaded.detail()));
            var javaEngine = new JavaTerrainComputer()) {
            for (int edge : new int[] { 4, 16, 64, 128 }) {
                var batch = TerrainBatch.rectangle(
                    new TerrainSpec(42, 16, -64, 319),
                    -500,
                    -200,
                    edge,
                    edge
                );
                if (!Arrays.equals(
                    javaEngine.sample(batch).heights(),
                    nativeEngine.sample(batch).heights()
                )) {
                    throw new IllegalStateException("Reference mismatch");
                }
                for (int i = 0; i < 100; i++) {
                    consume(javaEngine.sample(batch));
                    consume(nativeEngine.sample(batch));
                }
                double[] j = new double[7], r = new double[7];
                for (int i = 0; i < j.length; i++) {
                    // Alternate measurement order to reduce systematic ordering effects.
                    if (i % 2 == 0) {
                        j[i] = time(javaEngine, batch);
                        r[i] = time(nativeEngine, batch);
                    } else {
                        r[i] = time(nativeEngine, batch);
                        j[i] = time(javaEngine, batch);
                    }
                }
                Arrays.sort(j);
                Arrays.sort(r);
                System.out.printf(
                    java.util.Locale.ROOT,
                    "%d points: Java %.1f ns/point; Rust FFM %.1f ns/point%n",
                    batch.size(),
                    j[3],
                    r[3]
                );
            }
        }
        System.out.println("consume=" + sink);
    }

    private static double time(TerrainComputer engine, TerrainBatch batch) {
        int repetitions = Math.max(20, 16384 / batch.size());
        long start = System.nanoTime();
        for (int i = 0; i < repetitions; i++) {
            consume(engine.sample(batch));
        }
        return (double) (System.nanoTime() - start) / repetitions / batch.size();
    }

    private static void consume(TerrainResult result) {
        long checksum = 0;
        for (int i = 0; i < result.size(); i++) {
            checksum = checksum * 31 + result.height(i);
        }
        sink ^= checksum;
    }
}
