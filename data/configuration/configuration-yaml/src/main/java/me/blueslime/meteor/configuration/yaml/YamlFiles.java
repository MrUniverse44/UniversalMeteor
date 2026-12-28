package me.blueslime.meteor.configuration.yaml;

import me.blueslime.meteor.configuration.runtime.FileConfigurationSource;
import me.blueslime.meteor.serialization.api.SerializationLimits;
import java.nio.file.Path;

/** Convenience factory. All IO, validation and lifecycle behavior is in configuration-runtime. */
public final class YamlFiles {
    private YamlFiles() {}

    /** Human-edited files only. The ordinary format remains the faster non-comment path. */
    public static FileConfigurationSource commentedSource(Path path) {
        return commentedSource(path, SerializationLimits.DEFAULT, 8 * 1024 * 1024);
    }

    public static FileConfigurationSource commentedSource(
        Path path,
        SerializationLimits limits,
        int maxBytes
    ) {
        var format = new YamlFormat(limits);
        return new FileConfigurationSource(
            path,
            format,
            maxBytes,
            (document, previous) -> previous.map(text -> format.encodePreservingComments(document, text))
                .orElseGet(() -> format.encode(document))
        );
    }

    public static FileConfigurationSource source(Path path) {
        return new FileConfigurationSource(path, new YamlFormat());
    }

    public static FileConfigurationSource source(
        Path path,
        SerializationLimits limits,
        int maxBytes
    ) {
        return new FileConfigurationSource(path, new YamlFormat(limits), maxBytes);
    }
}
