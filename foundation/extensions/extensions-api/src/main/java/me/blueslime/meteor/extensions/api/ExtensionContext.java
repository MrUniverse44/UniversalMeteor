package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.container.api.ServiceResolver;

import me.blueslime.meteor.core.lifecycle.LifecycleContext;
import java.nio.file.Path;
import java.util.Optional;

/** Callback-scoped activation context. Implemented by extensions-runtime, not by the loader. */
public interface ExtensionContext extends ServiceResolver {
    ActivationId activation();

    ExtensionDescriptor descriptor();

    Path dataDirectory();

    LifecycleContext lifecycle();

    /** Lookup shared API services. Publication/ownership policy belongs to runtime. */
    @Override
    <T> Optional<T> find(Class<T> type);

    /** Compatibility for simple external contexts. The managed runtime overrides named lookup. */
    @Override
    default <T> Optional<T> find(ServiceKey<T> key) {
        return key.named() ? Optional.empty() : find(key.type());
    }

    /** Publish a generation-owned service during start. Not a global registry. */
    default <T> T provide(Class<T> type, T service) {
        throw new UnsupportedOperationException("Managed extension runtime required");
    }

    /** Publish a named, generation-owned service during start. */
    default <T> T provide(ServiceKey<T> key, T service) {
        if (key.named()) {
            throw new UnsupportedOperationException("Managed extension runtime required");
        }
        return provide(key.type(), service);
    }

    /**
     * Construct and inject a fresh object using the activation resolver. Publish its @Register
     * exports as one owned batch. Only during start. Resource lifecycle is explicit: use own(...)
     * for AutoCloseable objects.
     */
    default <T> T create(Class<T> type) {
        throw new UnsupportedOperationException("Managed extension runtime required");
    }

    /** Scoped capabilities. Not available on bare loader fixtures. */
    default ExtensionSession session() {
        throw new UnsupportedOperationException("Managed extension runtime required");
    }

    default <T extends AutoCloseable> T own(String name, T resource) {
        return lifecycle().own(name, resource);
    }
}
