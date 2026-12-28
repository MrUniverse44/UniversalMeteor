package me.blueslime.meteor.extensions.runtime;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.loader.*;
import java.util.*;

final class Artifact {
    final NamespacedKey id;
    final StagedJar staged;
    LoadedJar loaded;
    final Map<NamespacedKey, Activation> activations = new LinkedHashMap<>();
    Set<NamespacedKey> bound = Set.of();
    ExtensionState state = ExtensionState.STAGED;
    String diagnostic = "";

    Artifact(NamespacedKey id, StagedJar staged) {
        this.id = id;
        this.staged = staged;
    }

    List<ExtensionDescriptor> descriptors() {
        return staged.inspection().extensions();
    }

    boolean reloadable() {
        return descriptors().stream().allMatch(d -> d.reloadPolicy() == ReloadPolicy.HOT_RELOAD);
    }

    boolean hasLoader() {
        return loaded != null;
    }

    ArtifactSnapshot snapshot() {
        return new ArtifactSnapshot(
            id,
            staged.fingerprint().sha256(),
            state,
            loaded == null ? null : loaded.generation(),
            descriptors(),
            activations.values().stream().map(Activation::snapshot).toList(),
            bound,
            loaded == null ? 0 : loaded.activeLeases(),
            diagnostic
        );
    }
}
