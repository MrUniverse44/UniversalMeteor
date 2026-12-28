package me.blueslime.meteor.extensions.processor;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.extensions.api.*;
import me.blueslime.meteor.extensions.api.annotation.MeteorExtension;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;
import javax.tools.StandardLocation;
import java.io.IOException;
import java.util.*;

/** JSR 269 processor. No javac internals, reflection, runtime loader or platform dependency. */
@SupportedAnnotationTypes("me.blueslime.meteor.extensions.api.annotation.MeteorExtension")
@SupportedSourceVersion(SourceVersion.RELEASE_25)
public final class ExtensionProcessor extends AbstractProcessor {
    private record Entry(
        ExtensionDescriptor spec,
        TypeElement element
    ) {}

    private final Map<NamespacedKey, Entry> entries = new TreeMap<>();
    private final Set<String> seen = new HashSet<>();
    private boolean failed;

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        if (!round.processingOver()) {
            for (var element : round.getElementsAnnotatedWith(MeteorExtension.class)) {
                if (!(element instanceof TypeElement type)) {
                    error(element, "@MeteorExtension requires a class");
                    continue;
                }
                String binary = processingEnv.getElementUtils().getBinaryName(type).toString();
                if (!seen.add(binary)) {
                    continue;
                }
                try {
                    checkType(type);
                    var descriptor = descriptor(type, binary);
                    var duplicate = entries.putIfAbsent(descriptor.id(), new Entry(descriptor, type));
                    if (duplicate != null) {
                        error(
                            type,
                            "Duplicate extension id "
                                + descriptor.id()
                                + " (also declared by "
                                + duplicate.spec.entrypoint()
                                + ")"
                        );
                    }
                } catch (IllegalArgumentException ex) {
                    error(type, ex.getMessage());
                }
            }
        } else if (!failed && !round.errorRaised() && !entries.isEmpty()) {
            validateLocalGraph();
            if (!failed) {
                writeIndex();
            }
        }
        return true;
    }

    private void checkType(TypeElement type) {
        if (type.getKind() != ElementKind.CLASS
            || type.getModifiers().contains(Modifier.ABSTRACT)) {
            throw new IllegalArgumentException("Extension entrypoint must be a concrete class");
        }
        if (!type.getModifiers().contains(Modifier.PUBLIC)) {
            throw new IllegalArgumentException("Extension entrypoint must be public");
        }
        if (type.getNestingKind() == NestingKind.MEMBER
            && !type.getModifiers().contains(Modifier.STATIC)) {
            throw new IllegalArgumentException("Nested extension entrypoint must be static");
        }
        if (type.getNestingKind() != NestingKind.TOP_LEVEL
            && type.getNestingKind() != NestingKind.MEMBER) {
            throw new IllegalArgumentException(
                "Extension entrypoint must be a top-level or static member class"
            );
        }
        for (Element enclosing = type
            .getEnclosingElement(); enclosing instanceof TypeElement enclosingType; enclosing = enclosingType
                .getEnclosingElement()) {
            if (!enclosingType.getModifiers().contains(Modifier.PUBLIC)) {
                throw new IllegalArgumentException("Enclosing extension classes must be public");
            }
        }
        var api = processingEnv.getElementUtils().getTypeElement(Extension.class.getCanonicalName());
        var types = processingEnv.getTypeUtils();
        if (api == null
            || !types.isAssignable(types.erasure(type.asType()), types.erasure(api.asType()))) {
            throw new IllegalArgumentException(
                "Extension entrypoint must implement " + Extension.class.getCanonicalName()
            );
        }
        if (ElementFilter.constructorsIn(type.getEnclosedElements()).stream()
            .noneMatch(
                c -> c.getParameters().isEmpty()
                    && c.getModifiers().contains(Modifier.PUBLIC)
            )) {
            throw new IllegalArgumentException(
                "Extension entrypoint requires a public no-argument constructor"
            );
        }
    }

    private ExtensionDescriptor descriptor(TypeElement type, String binary) {
        var a = type.getAnnotation(MeteorExtension.class);
        var id = NamespacedKey.parse(a.id());
        var version = MeteorVersion.parse(a.version());
        var identity = new MeteorIdentity(id, version, a.name().isEmpty() ? id.toString() : a.name());
        var dependencies = Arrays.stream(a.dependencies())
            .map(
                d -> new ExtensionDependency(
                    NamespacedKey.parse(d.id()),
                    VersionRange.parse(d.versions()),
                    d.optional(),
                    unique(d.imports(), "dependency imports")
                )
            )
            .toList();
        var hosts = Arrays.stream(a.hosts())
            .map(
                d -> new HostDependency(
                    d.name(),
                    d.optional(),
                    unique(d.imports(), "host imports")
                )
            )
            .toList();
        return new ExtensionDescriptor(
            identity,
            binary,
            VersionRange.parse(a.meteorVersions()),
            a.priority(),
            unique(a.platforms(), "platforms"),
            unique(a.exports(), "exports"),
            dependencies,
            hosts,
            List.of(a.authors()),
            a.description(),
            a.dataDirectory(),
            a.reload()
        );
    }

    private static Set<String> unique(String[] values, String name) {
        var set = new TreeSet<String>();
        for (var value : values) {
            if (!set.add(value)) {
                throw new IllegalArgumentException("Duplicate " + name + " value: " + value);
            }
        }
        return set;
    }

    private void validateLocalGraph() {
        var degrees = new TreeMap<NamespacedKey, Integer>();
        var consumers = new HashMap<NamespacedKey, List<NamespacedKey>>();
        var directories = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (var entry : entries.values()) {
            var d = entry.spec;
            if (!d.dataDirectory().isEmpty() && !directories.add(d.dataDirectory())) {
                error(entry.element, "Duplicate named data directory: " + d.dataDirectory());
            }
            int count = 0;
            for (var dep : d.dependencies()) {
                var local = entries.get(dep.id());
                if (local == null) {
                    continue;
                } // External artifacts are validated by the runtime.
                count++;
                if (!dep.versions().contains(local.spec.identity().version())) {
                    error(entry.element, "Incompatible local extension version: " + dep.id());
                }
                for (var prefix : dep.imports()) {
                    if (local.spec.exports().stream()
                        .noneMatch(p -> ExtensionNames.covers(p, prefix))) {
                        error(
                            entry.element,
                            "Local extension " + dep.id() + " does not export " + prefix
                        );
                    }
                }
                consumers.computeIfAbsent(dep.id(), k -> new ArrayList<>()).add(d.id());
            }
            degrees.put(d.id(), count);
        }
        var ready = new PriorityQueue<NamespacedKey>();
        degrees.forEach(
            (id, n) -> {
                if (n == 0) {
                    ready.add(id);
                }
            }
        );
        int retired = 0;
        while (!ready.isEmpty()) {
            var id = ready.remove();
            retired++;
            for (var consumer : consumers.getOrDefault(id, List.of())) {
                if (degrees.compute(consumer, (k, n) -> n - 1) == 0) {
                    ready.add(consumer);
                }
            }
        }
        if (retired != entries.size()) {
            var unresolved = degrees.entrySet().stream()
                .filter(e -> e.getValue() > 0)
                .map(Map.Entry::getKey)
                .toList();
            error(
                entries.get(unresolved.getFirst()).element,
                "Cyclic local extension dependency or dependent of cycle: " + unresolved
            );
        }
    }

    private void writeIndex() {
        try {
            if (entries.size() > ExtensionDescriptorCodec.DEFAULT_ENTRYPOINT_LIMIT) {
                throw new IllegalArgumentException(
                    "Entrypoint count exceeds default loader limit; split the artifact"
                );
            }
            var bytes = ExtensionDescriptorCodec.encode(
                entries.values().stream().map(Entry::spec).toList()
            );
            if (bytes.length > ExtensionDescriptorCodec.DEFAULT_INDEX_BYTES) {
                throw new IllegalArgumentException(
                    "Generated index exceeds default loader byte limit; split the artifact"
                );
            }
            // If a previous build or a manually supplied index differs, require a clean build
            // rather
            // than silently merging partial incremental input and publishing stale entrypoints.
            var filer = processingEnv.getFiler();
            byte[] existing = null;
            try (var in = filer.getResource(
                StandardLocation.CLASS_OUTPUT,
                "",
                ExtensionDescriptorCodec.RESOURCE
            )
                .openInputStream()) {
                existing = in.readNBytes(ExtensionDescriptorCodec.DEFAULT_INDEX_BYTES + 1);
            } catch (IOException absent) {
                // No readable prior index. createResource below reports any actual write conflict.
            }
            if (existing != null && !Arrays.equals(bytes, existing)) {
                error(
                    null,
                    "An existing extension index differs from generated metadata. Remove manual index or perform a clean full build."
                );
                return;
            }
            var elements = entries.values().stream().map(Entry::element).toArray(Element[]::new);
            try (var out = filer.createResource(
                StandardLocation.CLASS_OUTPUT,
                "",
                ExtensionDescriptorCodec.RESOURCE,
                elements
            )
                .openOutputStream()) {
                out.write(bytes);
            }
        } catch (IOException | IllegalArgumentException ex) {
            error(null, "Cannot generate extension index: " + ex.getMessage());
        }
    }

    private void error(Element element, String message) {
        failed = true;
        if (element == null) {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message);
        } else {
            processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
        }
    }
}
