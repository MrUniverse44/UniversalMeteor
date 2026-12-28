package me.blueslime.meteor.platforms.localization.yaml;

import me.blueslime.meteor.configuration.api.ConfigSection;
import me.blueslime.meteor.configuration.yaml.YamlFiles;
import me.blueslime.meteor.platforms.runtime.host.ProjectPaths;
import me.blueslime.meteor.serialization.api.DataValue;
import me.blueslime.meteor.text.localization.MessageCatalog;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.locks.ReentrantLock;

/** Optional, trusted plugin-owned locale resources. Readers see one fully compiled generation. */
public final class LanguageFiles {
    public enum Mode {
        STATIC,
        DYNAMIC
    }

    public record Snapshot(
        long revision,
        Locale fallback,
        MessageCatalog.View catalog,
        Map<Locale, ConfigSection> documents
    ) {
        public Snapshot {
            documents = Map.copyOf(documents);
        }

        public ConfigSection raw(Locale locale) {
            var value = documents.get(locale);
            if (value == null) {
                value = documents.get(Locale.forLanguageTag(locale.getLanguage()));
            }
            return value == null ? documents.get(fallback) : value;
        }
    }

    private static final int MAX_FILES = 128;
    private static final long MAX_TOTAL_BYTES = 32L * 1024 * 1024;
    private final ProjectPaths paths;
    private final Mode mode;
    private final Path target;
    private final Map<Locale, String> resources;
    private final Optional<String> staticResource;
    private final Set<MessageCatalog.Key> keys;
    private final ReentrantLock mutation = new ReentrantLock();
    private final Locale initialFallback;
    private volatile Snapshot active;

    private LanguageFiles(
        ProjectPaths paths,
        Mode mode,
        Path target,
        Locale fallback,
        Map<Locale, String> resources,
        Optional<String> staticResource,
        Collection<MessageCatalog.Key> keys
    ) {
        this.paths = Objects.requireNonNull(paths);
        this.mode = Objects.requireNonNull(mode);
        this.target = Objects.requireNonNull(target);
        initialFallback = Objects.requireNonNull(fallback);
        if (fallback.getLanguage().isBlank()) {
            throw new IllegalArgumentException("Locale language required");
        }
        var copy = new LinkedHashMap<Locale, String>();
        for (var e : resources.entrySet()) {
            Locale locale = locale(e.getKey().toLanguageTag());
            if (copy.putIfAbsent(locale, resourceName(e.getValue())) != null) {
                throw new IllegalArgumentException("Duplicate resource locale");
            }
        }
        if (copy.size() > MAX_FILES) {
            throw new IllegalArgumentException("Locale resource limit");
        }
        this.resources = Map.copyOf(copy);
        this.staticResource = staticResource.map(LanguageFiles::resourceName);
        this.keys = Set.copyOf(keys);
        // Fail duplicate IDs before touching resources.
        new MessageCatalog(fallback, this.keys);
    }

    public static LanguageFiles staticFile(
        ProjectPaths paths,
        Path file,
        Locale fallback,
        String resource,
        Collection<MessageCatalog.Key> keys
    ) {
        return new LanguageFiles(
            paths,
            Mode.STATIC,
            file,
            fallback,
            Map.of(),
            Optional.ofNullable(resource),
            keys
        );
    }

    public static LanguageFiles dynamic(
        ProjectPaths paths,
        Path directory,
        Locale fallback,
        Map<Locale, String> resources,
        Collection<MessageCatalog.Key> keys
    ) {
        return new LanguageFiles(
            paths,
            Mode.DYNAMIC,
            directory,
            fallback,
            resources,
            Optional.empty(),
            keys
        );
    }

    public Mode mode() {
        return mode;
    }

    public Snapshot snapshot() {
        var current = active;
        if (current == null) {
            throw new IllegalStateException("Language files not initialized");
        }
        return current;
    }

    public MessageCatalog.View catalog() {
        return snapshot().catalog();
    }

    public Locale fallback() {
        return snapshot().fallback();
    }

    /**
     * Install only missing embedded defaults, then compile the complete generation. Existing
     * administrator files remain intact.
     */
    public Snapshot initialize(ProjectPaths.Resources source) throws IOException {
        mutation.lock();
        try {
            Locale fallback = active == null ? initialFallback : active.fallback();
            if (mode == Mode.STATIC) {
                if (staticResource.isPresent()) {
                    paths.install(target, staticResource.orElseThrow(), source);
                }
            } else {
                paths.directory(target);
                var existing = discover();
                for (var entry : resources.entrySet()) {
                    if (!existing.containsKey(entry.getKey())) {
                        var relative = target.resolve(entry.getKey().toLanguageTag() + ".yml");
                        paths.install(relative, entry.getValue(), source);
                    }
                }
            }
            return publish(fallback);
        } finally {
            mutation.unlock();
        }
    }

    /** Missing/invalid file or compile error leaves the previous complete catalog active. */
    public Snapshot reload() throws IOException {
        mutation.lock();
        try {
            return publish(active == null ? initialFallback : active.fallback());
        } finally {
            mutation.unlock();
        }
    }

    /** Locale changes are validated together with the whole bundle. */
    public Snapshot fallback(Locale locale) throws IOException {
        mutation.lock();
        try {
            return publish(locale(locale.toLanguageTag()));
        } finally {
            mutation.unlock();
        }
    }

    private Snapshot publish(Locale fallback) throws IOException {
        Map<Locale, Path> files = mode == Mode.STATIC ? Map.of(fallback, paths.resolve(target)) : discover();
        long total = 0;
        var documents = new LinkedHashMap<Locale, ConfigSection>();
        var messages = new LinkedHashMap<Locale, Map<String, String>>();
        for (var e : files.entrySet()) {
            Path path = e.getValue();
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("Not a regular language file: " + path.getFileName());
            }
            total = Math.addExact(total, Files.size(path));
            if (total > MAX_TOTAL_BYTES) {
                throw new IOException("Language bundle byte limit exceeded");
            }
            var document = YamlFiles.source(path)
                .read()
                .orElseThrow(() -> new IOException("Missing language file"));
            var flat = new LinkedHashMap<String, DataValue>();
            flatten(document, "", flat);
            var selected = new LinkedHashMap<String, String>();
            for (var key : keys) {
                var value = flat.get(key.id());
                if (value == null) {
                    continue;
                }
                selected.put(key.id(), text(value, key.id()));
            }
            documents.put(e.getKey(), new ConfigSection(document));
            messages.put(e.getKey(), Map.copyOf(selected));
        }
        var candidate = new MessageCatalog(fallback, keys);
        candidate.reload(messages);
        long rev = active == null ? 1 : Math.incrementExact(active.revision());
        return active = new Snapshot(rev, fallback, candidate.snapshot(), documents);
    }

    private Map<Locale, Path> discover() throws IOException {
        Path directory = paths.resolve(target);
        var result = new TreeMap<Locale, Path>(Comparator.comparing(Locale::toLanguageTag));
        try (var list = Files.list(directory)) {
            var iterator = list.iterator();
            while (iterator.hasNext()) {
                Path file = iterator.next();
                String name = file.getFileName().toString(), lower = name.toLowerCase(Locale.ROOT);
                if (!lower.endsWith(".yml") && !lower.endsWith(".yaml")) {
                    continue;
                }
                int suffix = lower.endsWith(".yaml") ? 5 : 4;
                Locale locale = locale(name.substring(0, name.length() - suffix));
                // Reject existing symlinks and duplicate spellings (en_US vs en-US).
                Path verified = paths.resolve(target.resolve(file.getFileName()));
                if (result.putIfAbsent(locale, verified) != null) {
                    throw new IOException("Duplicate locale: " + locale);
                }
                if (result.size() > MAX_FILES) {
                    throw new IOException("Locale file limit exceeded");
                }
            }
        }
        return result;
    }

    private static void flatten(
        DataValue.ObjectValue object,
        String parent,
        Map<String, DataValue> values
    ) {
        for (var e : object.values().entrySet()) {
            String key = parent.isEmpty() ? e.getKey() : parent + "." + e.getKey();
            if (e.getValue() instanceof DataValue.ObjectValue child) {
                flatten(child, key, values);
            } else if (values.putIfAbsent(key, e.getValue()) != null) {
                throw new IllegalArgumentException("Ambiguous language key: " + key);
            }
        }
    }

    private static String text(DataValue value, String key) {
        if (value instanceof DataValue.StringValue s) {
            return s.value();
        }
        if (value instanceof DataValue.ArrayValue list) {
            var lines = new ArrayList<String>();
            for (var item : list.values()) {
                if (!(item instanceof DataValue.StringValue s)) {
                    throw new IllegalArgumentException("Expected string list for " + key);
                }
                lines.add(s.value());
            }
            return String.join("\n", lines);
        }
        throw new IllegalArgumentException("Expected language text for " + key);
    }

    public static Locale locale(String name) {
        var result = new Locale.Builder()
            .setLanguageTag(Objects.requireNonNull(name).replace('_', '-'))
            .build();
        if (result.getLanguage().isBlank()) {
            throw new IllegalArgumentException("Invalid language tag: " + name);
        }
        return result;
    }

    private static String resourceName(String name) {
        return name.startsWith("/") ? name.substring(1) : name;
    }
}
