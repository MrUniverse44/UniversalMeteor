package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.extensions.api.*;
import java.util.*;

import static me.blueslime.meteor.extensions.loader.ExtensionLoadException.Reason.*;

/** Resolved package delegation. Absent optional imports reserve their packages. */
final class ClassRoutes {
    private static final Set<String> FIXED_PARENT = Set.of(
        "java",
        "jdk",
        "sun",
        "com.sun",
        "me.blueslime.meteor.core",
        "me.blueslime.meteor.extensions",
        "me.blueslime.meteor.serialization.api",
        "me.blueslime.meteor.configuration.api",
        "me.blueslime.meteor.container",
        "me.blueslime.meteor.implementation",
        "me.blueslime.meteor.modules.api",
        "me.blueslime.meteor.platforms.api",
        "me.blueslime.meteor.platforms.events",
        "me.blueslime.meteor.platforms.runtime.extensions",
        "me.blueslime.meteor.commands.api",
        "me.blueslime.meteor.commands.runtime.extensions",
        "me.blueslime.meteor.standalone.events",
        "me.blueslime.meteor.minecraft.model",
        "me.blueslime.meteor.proxy.common",
        "me.blueslime.meteor.storage.interfaces",
        "me.blueslime.meteor.storage.api",
        "me.blueslime.meteor.storage.codec",
        "me.blueslime.meteor.storage.runtime"
    );
    private static final Set<String> BOOT_PACKAGES = ModuleLayer.boot().modules().stream()
        .filter(
            m -> m.getClassLoader() == null
                || m.getClassLoader() == ClassLoader.getPlatformClassLoader()
        )
        .flatMap(m -> m.getPackages().stream())
        .collect(java.util.stream.Collectors.toUnmodifiableSet());

    record Route(
        String prefix,
        String owner,
        ClassLoader target
    ) {}

    final ClassLoader parent;
    final Set<String> parentPackages;
    final List<Route> routes = new ArrayList<>();
    final List<ClassProvider> fallbacks = new ArrayList<>();

    private ClassRoutes(LoadEnvironment environment) {
        parent = environment.parent();
        var roots = new HashSet<>(FIXED_PARENT);
        roots.addAll(environment.sharedParentPackages());
        parentPackages = Set.copyOf(roots);
        try {
            if (parent.loadClass(Extension.class.getName()) != Extension.class) {
                throw new ExtensionLoadException(
                    ROUTE_CONFLICT,
                    "Parent does not expose the canonical Extension API"
                );
            }
        } catch (ClassNotFoundException ex) {
            throw new ExtensionLoadException(
                ROUTE_CONFLICT,
                "Parent cannot see the canonical Extension API",
                ex
            );
        }
    }

    static ClassRoutes resolve(JarInspection inspection, LoadEnvironment environment) {
        var result = new ClassRoutes(environment);
        for (var provider : environment.providers()) {
            if (provider.kind() == ClassProvider.Kind.PLATFORM) {
                for (String prefix : provider.exports()) {
                    result.add(prefix, provider);
                }
            }
        }
        var local = new HashMap<String, ExtensionDescriptor>();
        for (var spec : inspection.extensions()) {
            local.put(spec.id().toString(), spec);
        }
        for (var spec : inspection.extensions()) {
            if (!spec.meteorVersions().contains(environment.meteorVersion())) {
                throw new ExtensionLoadException(
                    INCOMPATIBLE_DEPENDENCY,
                    spec.id()
                        + " requires Meteor "
                        + spec.meteorVersions()
                        + ", host is "
                        + environment.meteorVersion()
                );
            }
            if (!spec.supports(environment.platform())) {
                throw new ExtensionLoadException(
                    INCOMPATIBLE_DEPENDENCY,
                    spec.id() + " does not support " + environment.platform()
                );
            }
            for (var dependency : spec.dependencies()) {
                var localDependency = local.get(dependency.id().toString());
                if (localDependency != null) {
                    if (!dependency.versions().contains(localDependency.identity().version())) {
                        throw new ExtensionLoadException(
                            INCOMPATIBLE_DEPENDENCY,
                            "Local version mismatch: " + dependency.id()
                        );
                    }
                    for (var prefix : dependency.imports()) {
                        if (localDependency.exports().stream()
                            .noneMatch(p -> ExtensionNames.covers(p, prefix))) {
                            throw new ExtensionLoadException(
                                INCOMPATIBLE_DEPENDENCY,
                                "Local package not exported: " + prefix
                            );
                        }
                    }
                    continue; // Same archive, same loader.
                }
                var provider = find(environment, ClassProvider.Kind.EXTENSION, dependency.id().toString());
                if (provider != null && !dependency.versions().contains(provider.version())) {
                    throw new ExtensionLoadException(
                        INCOMPATIBLE_DEPENDENCY,
                        "Extension version mismatch: " + dependency.id()
                    );
                }
                result.bind(
                    provider,
                    dependency.optional(),
                    "extension:" + dependency.id(),
                    dependency.imports()
                );
            }
            for (var dependency : spec.hostDependencies()) {
                var provider = find(environment, ClassProvider.Kind.HOST, dependency.name());
                result.bind(
                    provider,
                    dependency.optional(),
                    "host:" + dependency.name(),
                    dependency.imports()
                );
            }
        }
        if (inspection.isLegacy()) {
            for (var spec : inspection.legacy()) {
                for (String dependency : spec.bukkitDependencies()) {
                    var provider = find(environment, ClassProvider.Kind.HOST, dependency);
                    if (provider == null) {
                        throw new ExtensionLoadException(
                            MISSING_DEPENDENCY,
                            "Missing legacy host plugin: " + dependency
                        );
                    }
                    for (String prefix : provider.exports()) {
                        result.add(prefix, provider);
                    }
                }
            }
            for (String id : environment.legacyFallbackHosts()) {
                var provider = find(environment, ClassProvider.Kind.HOST, id);
                if (provider == null) {
                    throw new ExtensionLoadException(
                        MISSING_DEPENDENCY,
                        "Unknown legacy fallback host: " + id
                    );
                }
                result.fallbacks.add(provider);
            }
        }
        for (var spec : inspection.extensions()) {
            for (var prefix : spec.exports()) {
                if (result.conflictsCanonical(prefix)
                    || result.routes.stream().anyMatch(r -> overlaps(prefix, r.prefix))) {
                    throw new ExtensionLoadException(
                        ROUTE_CONFLICT,
                        "Cannot export canonical/imported package: " + prefix
                    );
                }
            }
        }
        for (String binary : inspection.archiveClasses()) {
            String pkg = packageOf(binary);
            if (result.parentOnly(pkg) || result.route(pkg) != null) {
                throw new ExtensionLoadException(
                    ROUTE_CONFLICT,
                    "JAR defines a shared/imported class: " + binary
                );
            }
        }
        return result;
    }

    private static ClassProvider find(LoadEnvironment env, ClassProvider.Kind kind, String id) {
        return env.providers().stream()
            .filter(p -> p.kind() == kind && p.id().equals(id))
            .findFirst()
            .orElse(null);
    }

    private void bind(ClassProvider provider, boolean optional, String owner, Set<String> imports) {
        if (provider == null && !optional) {
            throw new ExtensionLoadException(MISSING_DEPENDENCY, "Missing " + owner);
        }
        for (String prefix : imports) {
            if (provider == null) {
                add(new Route(prefix, owner, null));
            } else {
                if (!provider.exposes(prefix)) {
                    throw new ExtensionLoadException(
                        INCOMPATIBLE_DEPENDENCY,
                        owner + " does not export " + prefix
                    );
                }
                add(prefix, provider);
            }
        }
    }

    private void add(String prefix, ClassProvider provider) {
        add(
            new Route(
                prefix,
                provider.kind().name().toLowerCase(Locale.ROOT) + ":" + provider.id(),
                provider.loader()
            )
        );
    }

    private void add(Route route) {
        if (conflictsCanonical(route.prefix)) {
            throw new ExtensionLoadException(
                ROUTE_CONFLICT,
                "Provider conflicts with canonical package: " + route.prefix
            );
        }
        for (var previous : routes) {
            if (overlaps(previous.prefix, route.prefix)) {
                if (!previous.owner.equals(route.owner) || previous.target != route.target) {
                    throw new ExtensionLoadException(
                        ROUTE_CONFLICT,
                        "Ambiguous package "
                            + previous.prefix
                            + " / "
                            + route.prefix
                            + " ("
                            + previous.owner
                            + ", "
                            + route.owner
                            + ")"
                    );
                }
                if (previous.prefix.equals(route.prefix)) {
                    return;
                }
            }
        }
        routes.add(route);
    }

    private boolean conflictsCanonical(String prefix) {
        return parentPackages.stream().anyMatch(p -> overlaps(p, prefix))
            || BOOT_PACKAGES.stream().anyMatch(p -> ExtensionNames.covers(prefix, p));
    }

    private static boolean overlaps(String a, String b) {
        return ExtensionNames.covers(a, b) || ExtensionNames.covers(b, a);
    }

    boolean parentOnly(String pkg) {
        return BOOT_PACKAGES.contains(pkg)
            || parentPackages.stream().anyMatch(p -> ExtensionNames.covers(p, pkg));
    }

    Route route(String pkg) {
        return routes.stream()
            .filter(r -> ExtensionNames.covers(r.prefix, pkg))
            .findFirst()
            .orElse(null);
    }

    static String packageOf(String binary) {
        int dot = binary.lastIndexOf('.');
        return dot < 0 ? "" : binary.substring(0, dot);
    }

    static String resourcePackage(String name) {
        int end = name.lastIndexOf('/');
        return end < 0 ? "" : name.substring(0, end).replace('/', '.');
    }
}
