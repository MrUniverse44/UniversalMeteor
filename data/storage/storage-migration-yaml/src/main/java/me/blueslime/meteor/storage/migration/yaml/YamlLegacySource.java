package me.blueslime.meteor.storage.migration.yaml;

import me.blueslime.meteor.storage.migration.*;
import me.blueslime.meteor.configuration.yaml.YamlFormat;
import me.blueslime.meteor.serialization.api.DataValue;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Reads exactly one v3 class folder. No writes, object deserialization or symlink traversal. */
public final class YamlLegacySource {
    private YamlLegacySource() {}

    public static LegacySnapshot read(Path folder, MigrationLimits limits) throws IOException {
        if (Files.isSymbolicLink(folder) || !Files.isDirectory(folder, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected real v3 class folder");
        }
        List<Path> files;
        try (var list = Files.list(folder)) {
            files = list.filter(p -> p.getFileName().toString().endsWith(".yml"))
                .limit((long) limits.records() + 1)
                .sorted()
                .toList();
        }
        if (files.size() > limits.records()) {
            throw new IOException("Legacy YAML record count limit");
        }
        var format = new YamlFormat();
        var out = LegacySnapshot.builder(limits);
        long total = 0;
        for (var file : files) {
            if (Files.isSymbolicLink(file)
                || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Expected regular legacy YAML file");
            }
            byte[] bytes;
            try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                bytes = in.readNBytes(limits.recordBytes() + 1);
            }
            total += bytes.length;
            if (bytes.length > limits.recordBytes() || total > limits.totalBytes()) {
                throw new IOException("Legacy YAML byte limit");
            }
            if (!(format.decode(LegacyValues.utf8(bytes)) instanceof DataValue.ObjectValue row)) {
                throw new IOException("Legacy YAML entity must be an object");
            }
            var rawId = row.get("_id")
                .orElseThrow(
                    () -> new IllegalArgumentException("Missing legacy YAML _id")
                );
            if (!(rawId instanceof DataValue.StringValue id)) {
                throw new IOException("Legacy YAML saves _id as String");
            }
            String expected = id.value().replaceAll("[^A-Za-z0-9._-]", "_");
            if (!expected.endsWith(".yml")) {
                expected += ".yml";
            }
            if (!expected.equals(file.getFileName().toString())) {
                throw new IOException("YAML filename and physical ID disagree");
            }
            out.addRow(
                id.value(),
                file.getFileName().toString(),
                row,
                LegacyValues.digest(bytes),
                bytes.length,
                false
            );
            var raw = row.get("_extras")
                .orElseThrow(
                    () -> new IllegalArgumentException(
                        "Missing legacy YAML _extras"
                    )
                );
            if (!(raw instanceof DataValue.ArrayValue extras)) {
                throw new IOException("Legacy YAML _extras must be an array");
            }
            for (var alias : extras.values()) {
                if (!(alias instanceof DataValue.StringValue text)) {
                    throw new IOException("Legacy YAML _extras must contain strings");
                }
                out.addAlias(LegacyValues.normalizedAlias(text.value()), id.value());
            }
        }
        return out.build();
    }
}
