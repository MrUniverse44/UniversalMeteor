package me.blueslime.meteor.extensions.loader;

import java.lang.classfile.*;
import java.lang.reflect.AccessFlag;
import java.util.*;

/** Read v3's runtime-visible @Module from class bytes without loading any classes. */
final class LegacyDiscovery {
    private static final String ANNOTATION = "Lme/blueslime/meteor/modules/api/api/module/Module;";

    private LegacyDiscovery() {}

    private static final Set<String> KNOWN_BASES = Set.of(
        "me.blueslime.meteor.modules.api.api.PlatformModule",
        "me.blueslime.meteor.modules.handlers.UniversalPlatformModule",
        "me.blueslime.meteor.modules.handlers.PaperPlatformModule",
        "me.blueslime.meteor.modules.handlers.SpigotPlatformModule",
        "me.blueslime.meteor.modules.handlers.BungeePlatformModule"
    );

    record Candidate(
        String name,
        String superclass,
        boolean concrete,
        LegacyModuleDescriptor annotation
    ) {}

    static Candidate discover(String expectedName, byte[] bytes) {
        var model = ClassFile.of().parse(bytes);
        if (!model.thisClass().asInternalName().replace('/', '.').equals(expectedName)) {
            throw new IllegalArgumentException(
                "Class name does not match archive entry: " + expectedName
            );
        }
        String parent = model.superclass().map(c -> c.asInternalName().replace('/', '.')).orElse("");
        boolean concrete = !(model.flags().has(AccessFlag.ABSTRACT)
            || model.flags().has(AccessFlag.INTERFACE)
            || model.flags().has(AccessFlag.ENUM)
            || model.flags().has(AccessFlag.ANNOTATION));
        var attrs = model.findAttribute(Attributes.runtimeVisibleAnnotations());
        if (!concrete || attrs.isEmpty()) {
            return new Candidate(expectedName, parent, concrete, null);
        }
        for (var annotation : attrs.get().annotations()) {
            if (!annotation.className().stringValue().equals(ANNOTATION)) {
                continue;
            }
            var values = new HashMap<String, AnnotationValue>();
            for (var element : annotation.elements()) {
                if (values.put(element.name().stringValue(), element.value()) != null) {
                    throw new IllegalArgumentException("Duplicate legacy annotation element");
                }
            }
            var id = string(values, "id", "");
            return new Candidate(
                expectedName,
                parent,
                true,
                new LegacyModuleDescriptor(
                    expectedName,
                    true,
                    id,
                    string(values, "name", "Unknown Module"),
                    string(values, "version", "0.0"),
                    strings(values, "authors"),
                    string(values, "description", ""),
                    strings(values, "dependencies"),
                    strings(values, "bukkitDependencies"),
                    string(values, "folderName", ""),
                    integer(values, "priority", 0),
                    string(values, "platform", "ALL")
                )
            );
        }
        return new Candidate(expectedName, parent, concrete, null);
    }

    static List<LegacyModuleDescriptor> select(Map<String, Candidate> candidates, int max) {
        var result = new ArrayList<LegacyModuleDescriptor>();
        var seenIds = new HashSet<String>();
        var knownAncestry = new HashMap<String, Boolean>();
        for (var candidate : candidates.values()) {
            if (!candidate.concrete || KNOWN_BASES.contains(candidate.name)) {
                continue;
            }
            var spec = candidate.annotation;
            if (spec == null
                && !candidate.name.contains("$")
                && derives(candidate.name, candidates, knownAncestry)) {
                String name = candidate.name.substring(candidate.name.lastIndexOf('.') + 1);
                spec = new LegacyModuleDescriptor(
                    candidate.name,
                    false,
                    name,
                    name,
                    "1.0.0",
                    List.of(),
                    "",
                    List.of(),
                    List.of(),
                    name,
                    0,
                    ""
                );
            }
            if (spec == null) {
                continue;
            }
            if (!seenIds.add(spec.id())) {
                throw new IllegalArgumentException("Duplicate legacy id: " + spec.id());
            }
            result.add(spec);
            if (result.size() > max) {
                throw new IllegalArgumentException("Too many legacy entrypoints");
            }
        }
        return List.copyOf(result);
    }

    // Iterative memoized superclass traversal. No recursion on adversarial hierarchies.
    private static boolean derives(
        String name,
        Map<String, Candidate> candidates,
        Map<String, Boolean> memo
    ) {
        var path = new LinkedHashSet<String>();
        String current = name;
        boolean legacy;
        for (;;) {
            if (KNOWN_BASES.contains(current)) {
                legacy = true;
                break;
            }
            var cached = memo.get(current);
            if (cached != null) {
                legacy = cached;
                break;
            }
            var candidate = candidates.get(current);
            if (candidate == null || !path.add(current)) {
                legacy = false;
                break;
            }
            current = candidate.superclass;
        }
        for (String entry : path) {
            memo.put(entry, legacy);
        }
        return legacy;
    }

    private static String string(Map<String, AnnotationValue> values, String key, String fallback) {
        var value = values.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof AnnotationValue.OfString text) {
            return text.stringValue();
        }
        throw new IllegalArgumentException("Invalid legacy string: " + key);
    }

    private static int integer(Map<String, AnnotationValue> values, String key, int fallback) {
        var value = values.get(key);
        if (value == null) {
            return fallback;
        }
        if (value instanceof AnnotationValue.OfInt number) {
            return number.intValue();
        }
        throw new IllegalArgumentException("Invalid legacy int: " + key);
    }

    private static List<String> strings(Map<String, AnnotationValue> values, String key) {
        var value = values.get(key);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof AnnotationValue.OfArray array)) {
            throw new IllegalArgumentException("Invalid legacy array: " + key);
        }
        var result = new ArrayList<String>();
        for (var item : array.values()) {
            if (!(item instanceof AnnotationValue.OfString text)) {
                throw new IllegalArgumentException("Invalid legacy array item: " + key);
            }
            if (!text.stringValue().isBlank()) {
                result.add(text.stringValue());
            }
        }
        return List.copyOf(result);
    }
}
