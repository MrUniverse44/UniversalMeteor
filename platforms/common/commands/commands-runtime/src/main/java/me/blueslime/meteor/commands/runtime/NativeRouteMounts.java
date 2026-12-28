package me.blueslime.meteor.commands.runtime;

import me.blueslime.meteor.commands.api.*;
import java.util.*;
import java.util.function.Consumer;

/**
 * Native-host-owned generation reconciliation. Call on the native adapter's supported registration
 * lane. Only detached route descriptions and native handles are retained. User callbacks remain
 * exclusively in CommandRuntime.
 */
public final class NativeRouteMounts<H> implements AutoCloseable {
    public interface Port<H> {
        Optional<H> mount(CommandRoute route);

        void unmount(H handle);
    }

    private final CommandService service;
    private final Port<H> port;
    private final Consumer<RuntimeException> diagnostics;
    private final Map<CommandRoute.Token, H> owned = new LinkedHashMap<>();
    private boolean sealed;

    public NativeRouteMounts(
        CommandService service,
        Port<H> port,
        Consumer<RuntimeException> diagnostics
    ) {
        this.service = Objects.requireNonNull(service);
        this.port = Objects.requireNonNull(port);
        this.diagnostics = Objects.requireNonNull(diagnostics);
    }

    public synchronized void reconcile() {
        if (sealed) {
            return;
        }
        for (var entry : new ArrayList<>(owned.entrySet())) {
            if (service.isCurrent(entry.getKey())) {
                continue;
            }
            try {
                port.unmount(entry.getValue());
                owned.remove(entry.getKey());
            } catch (RuntimeException e) {
                diagnostics.accept(e);
            }
        }
        for (var route : service.routes().routes()) {
            if (!service.isCurrent(route.token()) || owned.containsKey(route.token())) {
                continue;
            }
            try {
                var handle = port.mount(route);
                if (handle.isPresent()) {
                    owned.put(route.token(), handle.get());
                    // Registration may have been concurrently retired. Never leave a newly stale
                    // mount admitted.
                    if (!service.isCurrent(route.token())) {
                        port.unmount(handle.get());
                        owned.remove(route.token());
                    }
                }
            } catch (RuntimeException e) {
                diagnostics.accept(e);
            }
        }
    }

    public synchronized Set<CommandRoute.Token> mounted() {
        return Set.copyOf(owned.keySet());
    }

    @Override
    public synchronized void close() {
        sealed = true;
        RuntimeException failure = null;
        for (var entry : new ArrayList<>(owned.entrySet())) {
            try {
                port.unmount(entry.getValue());
                owned.remove(entry.getKey());
            } catch (RuntimeException error) {
                if (failure == null) {
                    failure = error;
                } else if (failure != error) {
                    failure.addSuppressed(error);
                }
            }
        }
        if (failure != null) {
            throw failure;
        } // retain outstanding native handles for retirement retry
    }
}
