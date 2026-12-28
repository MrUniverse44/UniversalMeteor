package me.blueslime.meteor.extensions.loader;

import java.util.Objects;

/** Content identity, not signature or authenticity. */
public record ArtifactFingerprint(
    String sha256,
    long bytes
) {
    public ArtifactFingerprint {
        if (!Objects.requireNonNull(sha256).matches("[0-9a-f]{64}") || bytes <= 0) {
            throw new IllegalArgumentException("Invalid artifact fingerprint");
        }
    }
}
