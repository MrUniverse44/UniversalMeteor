package me.blueslime.meteor.extensions.loader;

import java.io.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.HexFormat;

final class JarStager {
    private JarStager() {}

    static StagedJar stage(Path root, Path source, LoaderLimits limits) throws IOException {
        var before = Files.readAttributes(source, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile()
            || before.size() <= 0
            || before.size() > limits.archiveBytes()) {
            throw new IOException("Invalid or oversized incoming JAR: " + source);
        }
        Files.createDirectories(root);
        Path generation = Files.createTempDirectory(root.toRealPath(), "artifact-");
        Path copy = generation.resolve("extension.jar");
        try {
            ArtifactFingerprint fingerprint;
            try (var in = Files.newInputStream(source, LinkOption.NOFOLLOW_LINKS);
                var out = Files.newOutputStream(copy, StandardOpenOption.CREATE_NEW)) {
                fingerprint = transfer(in, out, limits.archiveBytes());
            }
            var after = Files.readAttributes(
                source,
                BasicFileAttributes.class,
                LinkOption.NOFOLLOW_LINKS
            );
            if (!after.isRegularFile()
                || before.size() != fingerprint.bytes()
                || after.size() != before.size()
                || !before.lastModifiedTime().equals(after.lastModifiedTime())
                || !java.util.Objects.equals(before.fileKey(), after.fileKey())) {
                throw new IOException("Incoming JAR changed while staging: " + source);
            }
            return new StagedJar(copy, fingerprint, JarInspector.inspect(copy, limits));
        } catch (IOException | RuntimeException | Error ex) {
            try {
                Files.deleteIfExists(copy);
                Files.deleteIfExists(generation);
            } catch (IOException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }

    static ArtifactFingerprint fingerprint(Path path, long limit) throws IOException {
        try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
            return transfer(input, OutputStream.nullOutputStream(), limit);
        }
    }

    private static ArtifactFingerprint transfer(InputStream in, OutputStream out, long limit)
        throws IOException {
        MessageDigest hash;
        try {
            hash = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new AssertionError(ex);
        }
        byte[] buffer = new byte[64 * 1024];
        long count = 0;
        int n;
        while ((n = in.read(buffer)) != -1) {
            if (n > limit - count) {
                throw new IOException("Archive exceeds compressed byte limit");
            }
            out.write(buffer, 0, n);
            hash.update(buffer, 0, n);
            count += n;
        }
        if (count == 0) {
            throw new IOException("Empty JAR");
        }
        return new ArtifactFingerprint(HexFormat.of().formatHex(hash.digest()), count);
    }
}
