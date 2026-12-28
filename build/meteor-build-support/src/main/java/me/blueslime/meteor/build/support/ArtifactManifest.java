package me.blueslime.meteor.build.support;

import java.io.*;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.*;
import java.util.*;

public record ArtifactManifest(
    List<Entry> entries
) {

    private static final String HEADER = "meteor-artifact-manifest-v1\n";
    public static final int MAX_BYTES = 8 * 1024 * 1024;
    public static final int MAX_ENTRIES = 20_000;

    public record Entry(
        String path,
        long size,
        String sha256
    ) {
        public Entry {
            validatePath(path);
            if (size < 0 || sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid artifact digest");
            }
        }
    }

    public ArtifactManifest {
        entries = List.copyOf(entries);
        if (entries.size() > MAX_ENTRIES) {
            throw new IllegalArgumentException("Manifest entry limit");
        }
        String prior = null;

        for (var entry : entries) {
            if (prior != null && prior.compareTo(entry.path()) >= 0) {
                throw new IllegalArgumentException(
                    "Duplicate/unsorted artifact path " + entry.path()
                );
            }
            prior = entry.path();
        }
    }

    private static void validatePath(String path) {
        Objects.requireNonNull(path);
        if (path.isEmpty()
            || path.length() > 1024
            || path.indexOf('\\') >= 0
            || path.indexOf(':') >= 0
            || path.codePoints().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid manifest path");
        }

        for (var segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Nonrelative manifest path");
            }
        }
    }

    public static ArtifactManifest scan(Path root) throws IOException {
        var base = checkedRoot(root);
        var entries = new ArrayList<Entry>();
        Files.walkFileTree(
            base,
            Set.of(),
            64,
            new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                    if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                        throw new IOException(
                            "Non-regular/symlink artifact: " + base.relativize(file)
                        );
                    }
                    if (entries.size() >= MAX_ENTRIES) {
                        throw new IOException("Artifact count limit exceeded");
                    }
                    entries.add(digest(base, file, attrs));
                    return FileVisitResult.CONTINUE;
                }
            }
        );
        entries.sort(Comparator.comparing(Entry::path));
        return new ArtifactManifest(entries);
    }

    private static Path checkedRoot(Path root) throws IOException {
        Objects.requireNonNull(root);
        if (Files.isSymbolicLink(root) || !Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Expected a real local artifact directory");
        }
        return root.toRealPath();
    }

    private static Entry digest(Path base, Path file, BasicFileAttributes before)
        throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError(impossible);
        }
        long size = 0;
        try (InputStream in = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            var buffer = new byte[64 * 1024];
            for (int n; (n = in.read(buffer)) != -1;) {
                digest.update(buffer, 0, n);
                size = Math.addExact(size, n);
            }
        }
        var after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);

        if (!after.isRegularFile()
            || size != before.size()
            || size != after.size()
            || !Objects.equals(before.fileKey(), after.fileKey())
            || !before.lastModifiedTime().equals(after.lastModifiedTime())) {
            throw new IOException("Artifact changed during hashing: " + base.relativize(file));
        }

        return new Entry(
            base.relativize(file).toString().replace(File.separatorChar, '/'),
            size,
            HexFormat.of().formatHex(digest.digest())
        );
    }

    public byte[] encode() {
        var out = new StringBuilder(HEADER);
        for (var entry : entries) {
            out.append(entry.sha256())
                .append('\t')
                .append(entry.size())
                .append('\t')
                .append(entry.path())
                .append('\n');
        }
        byte[] data = out.toString().getBytes(StandardCharsets.UTF_8);
        if (data.length > MAX_BYTES) {
            throw new IllegalArgumentException("Manifest byte limit");
        }
        return data;
    }

    public static ArtifactManifest decode(InputStream input) throws IOException {
        byte[] bytes = Objects.requireNonNull(input).readNBytes(MAX_BYTES + 1);

        if (bytes.length > MAX_BYTES) {
            throw new IOException("Manifest byte limit");
        }

        String text;
        try {
            text = StandardCharsets.UTF_8
                .newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
                .toString();
        } catch (CharacterCodingException e) {
            throw new IOException("Invalid manifest UTF-8", e);
        }

        if (!text.startsWith(HEADER) || !text.endsWith("\n")) {
            throw new IOException("Invalid manifest header/termination");
        }
        var rows = text.substring(HEADER.length()).split("\n", -1);
        if (rows.length > MAX_ENTRIES + 1) {
            throw new IOException("Manifest entry limit");
        }
        var entries = new ArrayList<Entry>(rows.length - 1);

        try {
            for (int i = 0; i < rows.length - 1; i++) {
                var parts = rows[i].split("\t", -1);
                if (parts.length != 3) {
                    throw new IllegalArgumentException("Invalid manifest row");
                }
                entries.add(new Entry(parts[2], Long.parseLong(parts[1]), parts[0]));
            }
            var manifest = new ArtifactManifest(entries);
            if (!Arrays.equals(bytes, manifest.encode())) {
                throw new IllegalArgumentException("Noncanonical artifact manifest");
            }
            return manifest;
        } catch (IllegalArgumentException e) {
            throw new IOException("Invalid artifact manifest", e);
        }
    }

    public void verify(Path root) throws IOException {
        var actual = scan(root);
        if (!equals(actual)) {
            throw new IOException(
                "Artifact inventory mismatch: missing, unexpected or changed files"
            );
        }
    }

    public byte[] sign(PrivateKey key) throws GeneralSecurityException {
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(Objects.requireNonNull(key));
        signer.update(encode());
        return signer.sign();
    }

    public boolean verifySignature(PublicKey key, byte[] sig) throws GeneralSecurityException {
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(Objects.requireNonNull(key));
        verifier.update(encode());
        return verifier.verify(Objects.requireNonNull(sig));
    }
}
