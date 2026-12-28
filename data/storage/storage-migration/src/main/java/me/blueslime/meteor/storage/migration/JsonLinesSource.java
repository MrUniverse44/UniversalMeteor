package me.blueslime.meteor.storage.migration;

import java.io.*;
import java.util.*;

/**
 * One legacy document per line (mongoexport/JSONL), with a separately supplied complete naming
 * inventory.
 */
public final class JsonLinesSource {
    private JsonLinesSource() {}

    public static LegacySnapshot read(
        InputStream input,
        String sourceName,
        Map<String, String> aliases,
        MigrationLimits limits
    )
        throws IOException {
        Objects.requireNonNull(input);
        Objects.requireNonNull(sourceName);
        Objects.requireNonNull(aliases);
        var builder = LegacySnapshot.builder(limits);
        var buffered = new BufferedInputStream(input);
        var line = new ByteArrayOutputStream();
        long inputBytes = 0;
        int number = 1;
        for (int b; (b = buffered.read()) != -1;) {
            if (++inputBytes > limits.totalBytes()) {
                throw new IOException("Legacy JSONL byte limit");
            }
            if (b == '\n') {
                if (line.size() > 0) {
                    add(builder, line.toByteArray(), sourceName, number, limits);
                }
                line.reset();
                number++;
                continue;
            }
            if (line.size() >= limits.recordBytes()) {
                throw new IOException("Legacy JSONL record limit");
            }
            line.write(b);
        }
        if (line.size() > 0) {
            add(builder, line.toByteArray(), sourceName, number, limits);
        }
        aliases.forEach(builder::addAlias);
        return builder.build();
    }

    private static void add(
        LegacySnapshot.Builder builder,
        byte[] bytes,
        String source,
        int number,
        MigrationLimits limits
    ) {
        if (LegacyValues.utf8(bytes).isBlank()) {
            return;
        }
        var row = LegacyValues.json(bytes, limits);
        String id = LegacyValues.scalarText(
            row.get("_id")
                .orElseThrow(
                    () -> new IllegalArgumentException(
                        "Missing _id on JSONL line " + number
                    )
                )
        );
        builder.addRow(
            id,
            source + "#" + number,
            row,
            LegacyValues.digest(bytes),
            bytes.length,
            false
        );
    }
}
