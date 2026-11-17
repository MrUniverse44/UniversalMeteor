package me.blueslime.meteor.paper.extras.actions.compiler;

import me.blueslime.meteor.paper.extras.actions.exception.ActionCompileException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** File-backed .actions programs. Supports comments, UTF-8 and bounded @include. */
public final class ActionScriptLoader {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_LINES = 8192;
    private static final int MAX_DEPTH = 6;

    private ActionScriptLoader() { }

    public static List<String> load(Path path) {
        if (path == null) throw new IllegalArgumentException("Path cannot be null");
        Path file = path.toAbsolutePath().normalize();
        if (!file.getFileName().toString().endsWith(".actions"))
            throw new ActionCompileException("Expected .actions file: " + file);
        Path root = file.getParent();
        List<String> lines = new ArrayList<>();
        load(file, root, 0, new HashSet<>(), lines);
        return List.copyOf(lines);
    }

    private static void load(Path file, Path root, int depth,
                             Set<Path> visiting, List<String> output) {
        if (depth > MAX_DEPTH) throw new ActionCompileException("Too many .actions include levels");
        try {
            Path canonicalRoot = root.toRealPath();
            Path canonicalFile = file.toRealPath();
            if (!canonicalFile.startsWith(canonicalRoot))
                throw new ActionCompileException("Include escapes .actions directory: " + file);
            if (!visiting.add(canonicalFile))
                throw new ActionCompileException("Circular .actions include: " + file);
            if (Files.size(canonicalFile) > MAX_BYTES)
                throw new ActionCompileException(".actions file exceeds 1MB: " + file);
            try {
                List<String> content = Files.readAllLines(canonicalFile, StandardCharsets.UTF_8);
                for (int i = 0; i < content.size(); i++) {
                    String trimmed = content.get(i).strip();
                    if (i == 0 && trimmed.startsWith("\uFEFF")) trimmed = trimmed.substring(1).strip();
                    if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("//")) continue;
                    if (trimmed.startsWith("@include ")) {
                        String pathPart = trimmed.substring("@include ".length()).strip();
                        if (pathPart.startsWith("\"") && pathPart.endsWith("\"") && pathPart.length() > 2)
                            pathPart = pathPart.substring(1, pathPart.length() - 1);
                        if (pathPart.isBlank() || !pathPart.endsWith(".actions"))
                            throw new ActionCompileException("Invalid @include at " + file + ":" + (i + 1));
                        Path subpath = Path.of(pathPart);
                        if (subpath.isAbsolute()) throw new ActionCompileException("Absolute @include is forbidden");
                        load(canonicalFile.getParent().resolve(subpath).normalize(), root, depth + 1, visiting, output);
                    } else {
                        if (trimmed.length() > 16_384)
                            throw new ActionCompileException("Action line exceeds 16k characters");
                        output.add(trimmed);
                    }
                    if (output.size() > MAX_LINES)
                        throw new ActionCompileException(".actions exceeds " + MAX_LINES + " source lines");
                }
            } finally {
                visiting.remove(canonicalFile);
            }
        } catch (IOException e) {
            throw new ActionCompileException("Cannot read .actions: " + file, e);
        }
    }
}
