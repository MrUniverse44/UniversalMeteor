package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.extensions.api.Extension;
import java.lang.reflect.InvocationTargetException;
import java.util.Objects;
import java.util.concurrent.Callable;

import static me.blueslime.meteor.extensions.loader.ExtensionLoadException.Reason.*;

/** Exact entrypoint ownership token. The runtime must retire all work before releasing it. */
public final class EntrypointLease implements AutoCloseable {
    private LoadedJar owner;
    private final String key;
    private Class<?> type;
    private ClassLoader loader;
    private final boolean legacy;
    private boolean sealed;
    private int callbacks;

    EntrypointLease(
        LoadedJar owner,
        String key,
        Class<?> type,
        ClassLoader loader,
        boolean legacy
    ) {
        this.owner = owner;
        this.key = key;
        this.type = type;
        this.loader = loader;
        this.legacy = legacy;
    }

    public boolean legacy() {
        return legacy;
    }

    public synchronized boolean isClosed() {
        return owner == null;
    }

    public synchronized Class<?> type() {
        requireOpen();
        return type;
    }

    /**
     * Modern constructor invocation with the generation's TCCL. No lifecycle hook is called here.
     */
    public Extension instantiate() {
        if (legacy) {
            throw new IllegalStateException(
                "Legacy construction requires a platform compatibility adapter"
            );
        }
        try {
            return withContext(
                () -> type.asSubclass(Extension.class).getConstructor().newInstance()
            );
        } catch (InvocationTargetException ex) {
            throw new ExtensionLoadException(
                LINKAGE,
                "Extension constructor failed: " + key,
                ex.getCause()
            );
        } catch (Exception | LinkageError ex) {
            throw new ExtensionLoadException(LINKAGE, "Cannot instantiate extension: " + key, ex);
        }
    }

    /** Run an owned callback under this generation's TCCL, restoring the caller even on failure. */
    public <T> T withContext(Callable<T> callback) throws Exception {
        Objects.requireNonNull(callback);
        ClassLoader contextLoader;
        synchronized (this) {
            requireOpen();
            callbacks++;
            contextLoader = loader;
        }
        var thread = Thread.currentThread();
        var prior = thread.getContextClassLoader();
        try {
            thread.setContextClassLoader(contextLoader);
            return callback.call();
        } finally {
            try {
                thread.setContextClassLoader(prior);
            } finally {
                synchronized (this) {
                    callbacks--;
                }
            }
        }
    }

    private void requireOpen() {
        if (sealed || owner == null) {
            throw new ExtensionLoadException(CLOSED, "Entrypoint lease sealed: " + key);
        }
    }

    /** Calling close while a managed callback is active fails rather than closing underneath it. */
    @Override
    public synchronized void close() {
        sealed = true;
        if (owner == null) {
            return;
        }
        if (callbacks != 0) {
            throw new IllegalStateException(
                "Entrypoint still executing " + callbacks + " managed callback(s): " + key
            );
        }
        owner.release(key);
        owner = null;
        type = null;
        loader = null;
    }
}
