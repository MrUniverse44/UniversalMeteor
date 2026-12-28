package me.blueslime.meteor.build.support;

import java.io.IOException;
import java.nio.file.*;

public final class ArtifactManifestCli {

    private ArtifactManifestCli() {}

    public static void main(String[] args) throws IOException {
        if (args.length != 3) {
            throw new IllegalArgumentException(
                "Usage: create|verify <artifact-directory> <manifest>"
            );
        }
        Path root = Path.of(args[1]).toRealPath();
        Path file = Path.of(args[2]).toAbsolutePath().normalize();

        var parent = file.getParent().toRealPath();
        file = parent.resolve(file.getFileName());

        if (file.startsWith(root)) {
            throw new IllegalArgumentException("Keep the manifest outside the artifact directory");
        }
        if (Files.isSymbolicLink(file)) {
            throw new IOException("Manifest is a symbolic link");
        }

        switch (args[0]) {
        case "create" -> {
            var manifest = ArtifactManifest.scan(root);
            Path tmp = Files.createTempFile(parent, ".meteor-manifest-", ".tmp");
            try {
                Files.write(tmp, manifest.encode(), StandardOpenOption.TRUNCATE_EXISTING);
                try {
                    Files.move(
                        tmp,
                        file,
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    );
                } catch (AtomicMoveNotSupportedException e) {
                    Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            } finally {
                Files.deleteIfExists(tmp);
            }
            System.out.println(
                "Created manifest for " + manifest.entries().size() + " artifacts"
            );
        }
        case "verify" -> {
            try (var in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
                var manifest = ArtifactManifest.decode(in);
                manifest.verify(root);
                System.out.println("Verified " + manifest.entries().size() + " artifacts");
            }
        }
        default -> throw new IllegalArgumentException("Unknown manifest operation");
        }
    }
}
