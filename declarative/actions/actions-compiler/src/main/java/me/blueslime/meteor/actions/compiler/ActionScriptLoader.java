package me.blueslime.meteor.actions.compiler;

import java.io.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

/**
 * Bounded UTF-8 scripts. Includes are relative and confined to the entry directory, with cycle
 * detection.
 */
public final class ActionScriptLoader {
    private static final int MAX_BYTES = 1024 * 1024,
        MAX_DEPTH = 8,
        MAX_LINES = 8192,
        MAX_FILES = 128;

    private ActionScriptLoader() {}

    public static List<ActionSource> load(Path entry) throws IOException {
        var root = entry.toAbsolutePath().normalize().getParent();
        if (root == null) {
            throw new IOException("Script has no parent");
        }
        var realRoot = root.toRealPath();
        var loader = new Loader(realRoot);
        loader.visit(realRoot.resolve(entry.getFileName()), 0);
        return List.copyOf(loader.lines);
    }

    private static final class Loader {
        final Path root;
        final Set<Path> visiting = new HashSet<>();
        final List<ActionSource> lines = new ArrayList<>();
        int bytes, files;

        Loader(Path root) {
            this.root = root;
        }

        void visit(Path requested, int depth) throws IOException {
            if (depth > MAX_DEPTH || ++files > MAX_FILES) {
                throw new IOException("Action include depth/file limit: " + requested);
            }
            if (!requested.normalize().startsWith(root)
                || !requested.getFileName().toString().endsWith(".actions")) {
                throw new IOException(
                    "Include must be a .actions file inside script directory: " + requested
                );
            }
            var path = requested.toRealPath();
            if (!path.startsWith(root)
                || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
                || !visiting.add(path)) {
                throw new IOException("Invalid or circular action include: " + requested);
            }
            try {
                byte[] raw;
                try (var file = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                    raw = file.readNBytes(MAX_BYTES - bytes + 1);
                }
                bytes += raw.length;
                if (bytes > MAX_BYTES) {
                    throw new IOException("Script input limit exceeded");
                }
                String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
                String[] split = source.split("\\R", -1);
                for (int i = 0; i < split.length; i++) {
                    var text = split[i].strip();
                    if (text.isEmpty() || text.startsWith("#")) {
                        continue;
                    }
                    var line = new ActionSource(root.relativize(path).toString(), i + 1, split[i]);
                    if (text.startsWith("@include")
                        && (text.length() == 8 || Character.isWhitespace(text.charAt(8)))) {
                        String target = text.substring(8).strip();
                        if (target.length() >= 2
                            && (target.charAt(0) == '"' || target.charAt(0) == '\'')
                            && target.charAt(0) == target.charAt(target.length() - 1)) {
                            target = target.substring(1, target.length() - 1);
                        }
                        if (target.isBlank()) {
                            throw new ActionCompileException(line, "Missing include path");
                        }
                        Path relative = Path.of(target);
                        if (relative.isAbsolute()) {
                            throw new ActionCompileException(line, "Absolute includes forbidden");
                        }
                        try {
                            visit(path.getParent().resolve(relative).normalize(), depth + 1);
                        } catch (IOException e) {
                            throw new ActionCompileException(
                                line,
                                "Include failed: " + e.getMessage(),
                                e
                            );
                        }
                    } else {
                        if (lines.size() >= MAX_LINES) {
                            throw new ActionCompileException(line, "Script line limit");
                        }
                        lines.add(line);
                    }
                }
            } finally {
                visiting.remove(path);
            }
        }
    }
}
