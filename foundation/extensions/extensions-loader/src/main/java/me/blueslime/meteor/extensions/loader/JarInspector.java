package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.extensions.api.*;
import java.io.*;
import java.nio.file.Path;
import java.util.*;
import java.util.jar.*;
import java.util.zip.CRC32;

/** Validate the physical ZIP before using the effective runtime view. */
final class JarInspector {
    private JarInspector() {}

    static JarInspection inspect(Path path, LoaderLimits limits) throws IOException {
        try (var jar = new JarFile(path.toFile(), false, JarFile.OPEN_READ, Runtime.version())) {
            var names = new HashSet<String>();
            var archiveClasses = new TreeSet<String>();
            long total = 0;
            var entries = jar.entries();
            byte[] buffer = new byte[64 * 1024];
            while (entries.hasMoreElements()) {
                var entry = entries.nextElement();
                String name = entry.getName();
                validatePath(name, entry.isDirectory());
                if (!names.add(name)) {
                    throw new IOException("Duplicate JAR entry: " + name);
                }
                if (names.size() > limits.entries()) {
                    throw new IOException("Too many JAR entries");
                }
                if (name.equalsIgnoreCase("META-INF/INDEX.LIST")) {
                    throw new IOException("External JAR index is not supported");
                }
                if (entry.isDirectory() && entry.getSize() != 0) {
                    throw new IOException("Nonempty directory entry: " + name);
                }
                String logical = logicalName(name);
                String className = className(logical);
                if (className != null) {
                    archiveClasses.add(className);
                }
                long bound = limits.entryBytes();
                if (logical.endsWith(".class")) {
                    bound = Math.min(bound, limits.classBytes());
                }
                if (name.equals(ExtensionDescriptorCodec.RESOURCE)
                    || name.equalsIgnoreCase("META-INF/MANIFEST.MF")) {
                    bound = Math.min(bound, limits.descriptorBytes());
                }
                if (entry.getSize() < 0 || entry.getSize() > bound) {
                    throw new IOException("Oversized/unknown entry: " + name);
                }
                var crc = new CRC32();
                long size = 0;
                try (var input = jar.getInputStream(entry)) {
                    int n;
                    while ((n = input.read(buffer)) != -1) {
                        if (n > bound - size || n > limits.expandedBytes() - total) {
                            throw new IOException("Expanded archive limit exceeded: " + name);
                        }
                        crc.update(buffer, 0, n);
                        size += n;
                        total += n;
                    }
                }
                if (size != entry.getSize() || crc.getValue() != entry.getCrc()) {
                    throw new IOException("Corrupt JAR entry: " + name);
                }
            }
            var manifest = jar.getManifest();
            if (manifest != null
                && manifest.getMainAttributes().getValue(Attributes.Name.CLASS_PATH) != null) {
                throw new IOException(
                    "Manifest Class-Path is forbidden; declare dependencies explicitly"
                );
            }

            var effectiveClasses = new TreeSet<String>();
            var classEntries = new TreeMap<String, JarEntry>();
            try (var stream = jar.versionedStream()) {
                for (var entry : stream.toList()) {
                    // versionedStream returns logical names for selected multi-release classes.
                    String className = className(entry.getName());
                    if (className != null) {
                        if (classEntries.put(className, entry) != null) {
                            throw new IOException("Duplicate effective class: " + className);
                        }
                        effectiveClasses.add(className);
                    }
                }
            }
            var index = jar.getJarEntry(ExtensionDescriptorCodec.RESOURCE);
            if (index != null) {
                byte[] bytes = readBounded(jar, index, limits.descriptorBytes());
                var specs = ExtensionDescriptorCodec.decode(bytes, limits.entrypoints());
                for (var spec : specs) {
                    if (!effectiveClasses.contains(spec.entrypoint())) {
                        throw new IOException("Entrypoint not in JAR: " + spec.entrypoint());
                    }
                }
                return new JarInspection(specs, List.of(), effectiveClasses, archiveClasses);
            }
            var candidates = new TreeMap<String, LegacyDiscovery.Candidate>();
            for (var entry : classEntries.entrySet()) {
                candidates.put(
                    entry.getKey(),
                    LegacyDiscovery.discover(
                        entry.getKey(),
                        readBounded(jar, entry.getValue(), limits.classBytes())
                    )
                );
            }
            var legacy = LegacyDiscovery.select(candidates, limits.entrypoints());
            if (legacy.isEmpty()) {
                throw new IOException("No Meteor index or discoverable legacy entrypoints");
            }
            return new JarInspection(List.of(), legacy, effectiveClasses, archiveClasses);
        } catch (IllegalArgumentException ex) {
            throw new IOException(
                "Invalid extension metadata or class file in " + path.getFileName(),
                ex
            );
        }
    }

    static byte[] readBounded(JarFile jar, JarEntry entry, int limit) throws IOException {
        try (var input = jar.getInputStream(entry)) {
            byte[] data = input.readNBytes(limit + 1);
            if (data.length > limit) {
                throw new IOException("Entry exceeds metadata limit: " + entry.getName());
            }
            return data;
        }
    }

    private static void validatePath(String name, boolean directory) throws IOException {
        if (name.isEmpty()
            || name.startsWith("/")
            || name.indexOf('\\') >= 0
            || name.indexOf(':') >= 0
            || name.chars().anyMatch(Character::isISOControl)) {
            throw new IOException("Unsafe JAR path: " + name);
        }
        String path = directory ? name.substring(0, name.length() - 1) : name;
        for (String part : path.split("/", -1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) {
                throw new IOException("Unsafe JAR path: " + name);
            }
        }
    }

    /** Check protected classes even in versions not selected on this runtime. */
    private static String logicalName(String name) throws IOException {
        String prefix = "META-INF/versions/";
        if (!name.startsWith(prefix)) {
            return name;
        }
        String suffix = name.substring(prefix.length());
        if (suffix.isEmpty()
            || suffix.endsWith("/") && suffix.indexOf('/') == suffix.length() - 1) {
            return name;
        }
        int slash = suffix.indexOf('/');
        if (slash <= 0 || !suffix.substring(0, slash).matches("[1-9][0-9]*")) {
            throw new IOException("Invalid multi-release path: " + name);
        }
        return suffix.substring(slash + 1);
    }

    private static String className(String logical) throws IOException {
        if (!logical.endsWith(".class")
            || logical.startsWith("META-INF/")
            || logical.equals("module-info.class")
            || logical.endsWith("/package-info.class")
            || logical.equals("package-info.class")) {
            return null;
        }
        String binary = logical.substring(0, logical.length() - 6).replace('/', '.');
        try {
            return ExtensionNames.binaryName(binary);
        } catch (IllegalArgumentException ex) {
            throw new IOException("Invalid class path: " + logical, ex);
        }
    }
}
