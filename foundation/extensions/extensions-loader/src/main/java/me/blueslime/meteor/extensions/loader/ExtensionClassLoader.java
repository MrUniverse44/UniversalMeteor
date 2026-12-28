package me.blueslime.meteor.extensions.loader;

import java.io.*;
import java.net.*;
import java.util.*;

/**
 * Parent-only canonical classes, provider-only declared imports, local private classes, opt-in
 * legacy fallback. Not a sandbox. Close only after retirement.
 */
public final class ExtensionClassLoader extends URLClassLoader {
    static {
        registerAsParallelCapable();
    }

    private volatile ClassRoutes policy;
    private final Set<TrackedStream> streams = Collections.newSetFromMap(new IdentityHashMap<>());
    private volatile boolean closed;

    ExtensionClassLoader(URL archive, ClassRoutes policy) {
        super("meteor-extension-" + UUID.randomUUID(), new URL[] { archive }, policy.parent);
        this.policy = policy;
    }

    public boolean isClosed() {
        return closed;
    }

    @Override
    protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
        synchronized (getClassLoadingLock(name)) {
            var routes = policy;
            if (closed || routes == null) {
                throw new ClassNotFoundException("Extension loader closed: " + name);
            }
            Class<?> type = findLoadedClass(name);
            if (type == null) {
                String pkg = ClassRoutes.packageOf(name);
                if (routes.parentOnly(pkg)) {
                    type = routes.parent.loadClass(name);
                } else {
                    var route = routes.route(pkg);
                    if (route != null) {
                        if (route.target() == null) {
                            throw new ClassNotFoundException(
                                "Optional dependency absent: " + route.owner() + ": " + name
                            );
                        }
                        type = route.target().loadClass(name);
                    } else {
                        try {
                            type = findClass(name);
                        } catch (ClassNotFoundException localMiss) {
                            type = legacyClass(name, routes, localMiss);
                        }
                    }
                }
            }
            if (resolve) {
                resolveClass(type);
            }
            return type;
        }
    }

    private static Class<?> legacyClass(
        String name,
        ClassRoutes routes,
        ClassNotFoundException localMiss
    )
        throws ClassNotFoundException {
        Class<?> found = null;
        String owner = null;
        String pkg = ClassRoutes.packageOf(name);
        for (var provider : routes.fallbacks) {
            if (!provider.exposes(pkg)) {
                continue;
            }
            try {
                Class<?> type = provider.loader().loadClass(name);
                if (found != null && found != type) {
                    throw new LinkageError(
                        "Ambiguous legacy class "
                            + name
                            + " from "
                            + owner
                            + " and "
                            + provider.id()
                    );
                }
                found = type;
                owner = provider.id();
            } catch (ClassNotFoundException ignored) {
                /* only absence permits fallback */
            }
        }
        if (found == null) {
            throw localMiss;
        }
        return found;
    }

    @Override
    public URL getResource(String name) {
        try {
            var resources = getResources(name);
            return resources.hasMoreElements() ? resources.nextElement() : null;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    @Override
    public Enumeration<URL> getResources(String name) throws IOException {
        Objects.requireNonNull(name);
        var routes = policy;
        if (closed
            || routes == null
            || name.startsWith("/")
            || name.indexOf('\\') >= 0
            || name.contains("../")) {
            return Collections.emptyEnumeration();
        }
        var result = new LinkedHashMap<String, URL>();
        boolean service = name.startsWith("META-INF/services/");
        String pkg = service
            ? ClassRoutes.packageOf(name.substring("META-INF/services/".length()))
            : ClassRoutes.resourcePackage(name);
        if (service) {
            collect(result, findResources(name));
        } // Local providers even for shared service APIs.
        if (routes.parentOnly(pkg)) {
            collect(result, routes.parent.getResources(name));
        } else {
            var route = routes.route(pkg);
            if (route != null) {
                if (route.target() != null) {
                    collect(result, route.target().getResources(name));
                }
            } else {
                if (!service) {
                    collect(result, findResources(name));
                }
                if (result.isEmpty() || service) {
                    var fallback = new LinkedHashMap<String, URL>();
                    for (var provider : routes.fallbacks) {
                        if (provider.exposes(pkg)) {
                            collect(fallback, provider.loader().getResources(name));
                        }
                    }
                    if (!service && fallback.size() > 1) {
                        throw new IOException("Ambiguous legacy resource: " + name);
                    }
                    result.putAll(fallback);
                }
            }
        }
        return Collections.enumeration(result.values());
    }

    private static void collect(Map<String, URL> result, Enumeration<URL> urls) {
        while (urls.hasMoreElements()) {
            var url = urls.nextElement();
            // URL.equals can trigger DNS. Resource identity is its external form.
            result.putIfAbsent(url.toExternalForm(), url);
        }
    }

    /** Non-cached connection. Streams are closed by callers or loader retirement. */
    @Override
    public InputStream getResourceAsStream(String name) {
        var url = getResource(name);
        if (url == null) {
            return null;
        }
        synchronized (streams) {
            if (closed) {
                return null;
            }
            try {
                var connection = url.openConnection();
                connection.setUseCaches(false);
                var stream = new TrackedStream(connection.getInputStream());
                streams.add(stream);
                return stream;
            } catch (IOException ex) {
                throw new UncheckedIOException("Cannot open " + name, ex);
            }
        }
    }

    private final class TrackedStream extends FilterInputStream {
        TrackedStream(InputStream delegate) {
            super(delegate);
        }

        @Override
        public void close() throws IOException {
            synchronized (streams) {
                if (!streams.contains(this)) {
                    return;
                }
                super.close();
                streams.remove(this);
            }
        }
    }

    @Override
    public void close() throws IOException {
        closed = true;
        policy = null; // Release borrowed provider references, never close their loaders.
        IOException failure = null;
        synchronized (streams) {
            for (var stream : List.copyOf(streams)) {
                try {
                    stream.close();
                } catch (IOException ex) {
                    if (failure == null) {
                        failure = ex;
                    } else {
                        failure.addSuppressed(ex);
                    }
                }
            }
        }
        try {
            super.close();
        } catch (IOException ex) {
            if (failure == null) {
                failure = ex;
            } else {
                failure.addSuppressed(ex);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }
}
