package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.api.*;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Read-only state, with no classloader-bearing objects. Null generation means no owned loader. */
public record ArtifactSnapshot(
    NamespacedKey artifact,
    String sha256,
    ExtensionState state,
    UUID generation,
    List<ExtensionDescriptor> descriptors,
    List<ActivationSnapshot> activations,
    Set<NamespacedKey> boundArtifacts,
    int openLoaderLeases,
    String diagnostic
) {
    public ArtifactSnapshot {
        descriptors = List.copyOf(descriptors);
        activations = List.copyOf(activations);
        boundArtifacts = Set.copyOf(boundArtifacts);
    }

    public record ActivationSnapshot(
        ActivationId activation,
        ExtensionState state,
        int tasks,
        int timers,
        int callbacks
    ) {}
}
