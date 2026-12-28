package me.blueslime.meteor.configuration.api;

import java.util.Objects;

/** Path plus safe diagnostic. Path "$" identifies the document or runtime operation. */
public record ConfigurationIssue(
    String path,
    String message
) {
    public ConfigurationIssue {
        Objects.requireNonNull(path);
        Objects.requireNonNull(message);
    }

    public static ConfigurationIssue at(ConfigPath path, String message) {
        return new ConfigurationIssue(path.toString(), message);
    }
}
