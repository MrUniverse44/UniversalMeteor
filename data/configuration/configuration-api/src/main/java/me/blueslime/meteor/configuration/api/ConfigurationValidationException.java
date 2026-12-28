package me.blueslime.meteor.configuration.api;

import java.util.List;

public final class ConfigurationValidationException extends RuntimeException {
    private final List<ConfigurationIssue> issues;

    public ConfigurationValidationException(List<ConfigurationIssue> issues) {
        super("Configuration validation failed (" + issues.size() + " issue(s))");
        this.issues = List.copyOf(issues);
        if (this.issues.isEmpty()) {
            throw new IllegalArgumentException("At least one issue is required");
        }
    }

    public ConfigurationValidationException(ConfigPath path, String message) {
        this(List.of(ConfigurationIssue.at(path, message)));
    }

    public List<ConfigurationIssue> issues() {
        return issues;
    }
}
