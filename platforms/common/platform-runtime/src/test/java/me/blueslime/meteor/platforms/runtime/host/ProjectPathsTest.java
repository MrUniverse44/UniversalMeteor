package me.blueslime.meteor.platforms.runtime.host;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class ProjectPathsTest {
    @TempDir
    Path root;

    @Test
    void installsExactTemplateWithoutOverwritingAndClosesInput() throws Exception {
        var paths = new ProjectPaths(root, 128);
        var contents = "# comment\nmessage: hello\n".getBytes(StandardCharsets.UTF_8);
        var closed = new java.util.concurrent.atomic.AtomicBoolean();
        var target = Path.of("sub", "config.yml");
        assertTrue(
            paths.install(
                target,
                "templates/config.yml",
                name -> new ByteArrayInputStream(contents) {
                    @Override
                    public void close() {
                        closed.set(true);
                    }
                }
            )
        );
        assertTrue(closed.get());
        assertArrayEquals(contents, Files.readAllBytes(paths.resolve(target)));
        assertFalse(
            paths.install(
                target,
                "templates/config.yml",
                name -> {
                    throw new AssertionError("opened existing");
                }
            )
        );
    }

    @Test
    void boundedAndConfined() throws Exception {
        var paths = new ProjectPaths(root, 4);
        assertThrows(IOException.class, () -> paths.resolve("../other.yml"));
        assertThrows(IOException.class, () -> paths.resolve(root));
        assertThrows(
            IOException.class,
            () -> paths.install(
                Path.of("huge"),
                "huge",
                x -> new ByteArrayInputStream(new byte[5])
            )
        );
        assertFalse(Files.exists(root.resolve("huge")));
        assertThrows(
            IOException.class,
            () -> paths.install(Path.of("missing"), "missing", x -> null)
        );
        assertFalse(Files.exists(root.resolve("missing")));
        assertThrows(
            IllegalArgumentException.class,
            () -> paths.install(Path.of("x"), "../r", x -> null)
        );
        Path external = Files.createDirectory(root.resolve("external"));
        try {
            Files.createSymbolicLink(root.resolve("link"), external);
        } catch (UnsupportedOperationException | IOException e) {
            return;
        }
        assertThrows(IOException.class, () -> paths.resolve("link/file"));
    }
}
