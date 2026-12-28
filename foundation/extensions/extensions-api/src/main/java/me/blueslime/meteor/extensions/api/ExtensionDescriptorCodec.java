package me.blueslime.meteor.extensions.api;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.MeteorVersion;
import me.blueslime.meteor.core.api.NamespacedKey;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.util.*;

/** Shared, deterministic UTF-8 properties index. No reflection or classloading. */
public final class ExtensionDescriptorCodec {
    public static final String RESOURCE = "META-INF/meteor/extensions.properties";
    public static final int FORMAT = 1;
    public static final int DEFAULT_ENTRYPOINT_LIMIT = 128;
    public static final int DEFAULT_INDEX_BYTES = 1 << 20;
    private static final int MAX_ITEMS = 1024;

    private ExtensionDescriptorCodec() {}

    public static List<ExtensionDescriptor> decode(byte[] bytes, int maxExtensions) {
        Objects.requireNonNull(bytes);
        if (maxExtensions < 1 || maxExtensions > MAX_ITEMS) {
            throw new IllegalArgumentException("Invalid extension limit");
        }
        var source = new Properties() {
            @Override
            public synchronized Object put(Object key, Object value) {
                if (containsKey(key)) {
                    throw new IllegalArgumentException("Duplicate descriptor key: " + key);
                }
                return super.put(key, value);
            }
        };
        try {
            String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            source.load(new StringReader(text));
        } catch (IOException ex) {
            throw new IllegalArgumentException("Invalid UTF-8 descriptor", ex);
        }
        var fields = new Fields(source);
        if (!Integer.toString(FORMAT).equals(fields.require("format"))) {
            throw new IllegalArgumentException("Unsupported descriptor format");
        }
        int count = fields.count("count", maxExtensions, true);
        if (count == 0) {
            throw new IllegalArgumentException("Empty extension index");
        }
        var descriptors = new ArrayList<ExtensionDescriptor>(count);
        for (int i = 0; i < count; i++) {
            String p = "extension." + i + ".";
            var identity = new MeteorIdentity(
                NamespacedKey.parse(fields.require(p + "id")),
                MeteorVersion.parse(fields.require(p + "version")),
                fields.require(p + "name")
            );
            var entrypoint = fields.require(p + "entrypoint");
            int priority = Integer.parseInt(fields.take(p + "priority", "0"));
            var platforms = fields.set(p + "platforms");
            var exports = fields.set(p + "exports");
            var deps = new ArrayList<ExtensionDependency>();
            for (int j = 0, n = fields.count(p + "dependencies.count", MAX_ITEMS, false); j < n; j++) {
                String d = p + "dependencies." + j + ".";
                deps.add(
                    new ExtensionDependency(
                        NamespacedKey.parse(fields.require(d + "id")),
                        VersionRange.parse(fields.take(d + "versions", "*")),
                        fields.bool(d + "optional"),
                        fields.set(d + "imports")
                    )
                );
            }
            var hosts = new ArrayList<HostDependency>();
            for (int j = 0, n = fields.count(p + "hosts.count", MAX_ITEMS, false); j < n; j++) {
                String d = p + "hosts." + j + ".";
                hosts.add(
                    new HostDependency(
                        fields.require(d + "name"),
                        fields.bool(d + "optional"),
                        fields.set(d + "imports")
                    )
                );
            }
            descriptors.add(
                new ExtensionDescriptor(
                    identity,
                    entrypoint,
                    VersionRange.parse(fields.take(p + "meteorVersions", "*")),
                    priority,
                    platforms,
                    exports,
                    deps,
                    hosts,
                    fields.list(p + "authors"),
                    fields.take(p + "description", ""),
                    fields.take(p + "dataDirectory", ""),
                    ReloadPolicy.valueOf(
                        fields.take(
                            p + "reload",
                            ReloadPolicy.RESTART_REQUIRED.name()
                        )
                    )
                )
            );
        }
        if (!source.isEmpty()) {
            throw new IllegalArgumentException(
                "Unknown descriptor keys: " + new TreeSet<>(source.stringPropertyNames())
            );
        }
        checkUnique(descriptors);
        return List.copyOf(descriptors);
    }

    public static byte[] encode(List<ExtensionDescriptor> descriptors) {
        descriptors = List.copyOf(descriptors);
        if (descriptors.isEmpty() || descriptors.size() > MAX_ITEMS) {
            throw new IllegalArgumentException("Invalid descriptor count");
        }
        checkUnique(descriptors);
        var fields = new TreeMap<String, String>();
        fields.put("format", Integer.toString(FORMAT));
        fields.put("count", Integer.toString(descriptors.size()));
        for (int i = 0; i < descriptors.size(); i++) {
            var spec = descriptors.get(i);
            String p = "extension." + i + ".";
            fields.put(p + "id", spec.id().toString());
            fields.put(p + "version", spec.identity().version().toString());
            fields.put(p + "name", spec.identity().displayName());
            fields.put(p + "entrypoint", spec.entrypoint());
            fields.put(p + "meteorVersions", spec.meteorVersions().toString());
            fields.put(p + "priority", Integer.toString(spec.priority()));
            fields.put(p + "description", spec.description());
            fields.put(p + "dataDirectory", spec.dataDirectory());
            fields.put(p + "reload", spec.reloadPolicy().name());
            writeList(fields, p + "authors", spec.authors());
            writeList(fields, p + "platforms", new TreeSet<>(spec.platforms()));
            writeList(fields, p + "exports", new TreeSet<>(spec.exports()));
            checkSize(spec.dependencies().size());
            fields.put(p + "dependencies.count", Integer.toString(spec.dependencies().size()));
            for (int j = 0; j < spec.dependencies().size(); j++) {
                var dep = spec.dependencies().get(j);
                String d = p + "dependencies." + j + ".";
                fields.put(d + "id", dep.id().toString());
                fields.put(d + "versions", dep.versions().toString());
                fields.put(d + "optional", Boolean.toString(dep.optional()));
                writeList(fields, d + "imports", new TreeSet<>(dep.imports()));
            }
            checkSize(spec.hostDependencies().size());
            fields.put(p + "hosts.count", Integer.toString(spec.hostDependencies().size()));
            for (int j = 0; j < spec.hostDependencies().size(); j++) {
                var dep = spec.hostDependencies().get(j);
                String d = p + "hosts." + j + ".";
                fields.put(d + "name", dep.name());
                fields.put(d + "optional", Boolean.toString(dep.optional()));
                writeList(fields, d + "imports", new TreeSet<>(dep.imports()));
            }
        }
        var out = new StringBuilder();
        fields.forEach((k, v) -> out.append(k).append('=').append(escape(v)).append('\n'));
        return out.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static void checkUnique(List<ExtensionDescriptor> descriptors) {
        var ids = new HashSet<NamespacedKey>();
        var entrypoints = new HashSet<String>();
        for (var spec : descriptors) {
            if (!ids.add(spec.id())) {
                throw new IllegalArgumentException("Duplicate extension id: " + spec.id());
            }
            if (!entrypoints.add(spec.entrypoint())) {
                throw new IllegalArgumentException("Duplicate entrypoint: " + spec.entrypoint());
            }
        }
    }

    private static void checkSize(int size) {
        if (size > MAX_ITEMS) {
            throw new IllegalArgumentException("Too many descriptor items");
        }
    }

    private static void writeList(
        Map<String, String> fields,
        String prefix,
        Collection<String> values
    ) {
        checkSize(values.size());
        fields.put(prefix + ".count", Integer.toString(values.size()));
        int i = 0;
        for (String value : values) {
            fields.put(prefix + "." + i++, value);
        }
    }

    private static String escape(String value) {
        var b = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
            case '\\' -> b.append("\\\\");
            case '\n' -> b.append("\\n");
            case '\r' -> b.append("\\r");
            case '\t' -> b.append("\\t");
            case '\f' -> b.append("\\f");
            case ' ' -> b.append(i == 0 ? "\\ " : " ");
            default -> {
                if (Character.isSurrogate(c) || Character.isISOControl(c)) {
                    b.append(String.format("\\u%04x", (int) c));
                } else {
                    b.append(c);
                }
            }
            }
        }
        return b.toString();
    }

    private record Fields(
        Properties values
    ) {
        String take(String key, String fallback) {
            var value = values.remove(key);
            return value == null ? fallback : (String) value;
        }

        String require(String key) {
            var value = take(key, null);
            if (value == null) {
                throw new IllegalArgumentException("Missing descriptor key: " + key);
            }
            return value;
        }

        int count(String key, int max, boolean required) {
            int count = Integer.parseInt(required ? require(key) : take(key, "0"));
            if (count < 0 || count > max) {
                throw new IllegalArgumentException("Invalid count: " + key);
            }
            return count;
        }

        boolean bool(String key) {
            return switch (take(key, "false")) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new IllegalArgumentException("Invalid boolean: " + key);
            };
        }

        List<String> list(String prefix) {
            int count = count(prefix + ".count", MAX_ITEMS, false);
            var result = new ArrayList<String>(count);
            for (int i = 0; i < count; i++) {
                result.add(require(prefix + "." + i));
            }
            return result;
        }

        Set<String> set(String prefix) {
            var list = list(prefix);
            var result = Set.copyOf(list);
            if (list.size() != result.size()) {
                throw new IllegalArgumentException("Duplicate list item: " + prefix);
            }
            return result;
        }
    }
}
