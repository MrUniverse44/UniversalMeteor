package me.blueslime.meteor.compute.ffm;

import me.blueslime.meteor.compute.api.*;

import java.io.IOException;
import java.io.InputStream;
import java.lang.foreign.*;
import java.lang.invoke.MethodHandle;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Explicit, opt-in native provider. No lookup in PATH, no bundled executable auto-loading. The
 * configured original binary and its expected SHA-256 must come from a trusted operator. Loading a
 * native binary is arbitrary native execution, not a JVM sandbox.
 */
public final class RustTerrainComputer implements TerrainComputer {
    private static final long MAX_LIBRARY_SIZE = 64L * 1024 * 1024;
    private static final ValueLayout.OfInt I32 = ValueLayout.JAVA_INT;
    private static final ValueLayout.OfLong I64 = ValueLayout.JAVA_LONG;
    private static final FunctionDescriptor SAMPLE = FunctionDescriptor.of(
        I32,
        I64,
        I32,
        I32,
        I32,
        ValueLayout.ADDRESS,
        I32,
        ValueLayout.ADDRESS,
        I32
    );

    public record Load(
        Optional<RustTerrainComputer> engine,
        String detail
    ) {
        public Load {
            Objects.requireNonNull(engine);
            Objects.requireNonNull(detail);
        }
    }

    private final Arena lifetime;
    private final MethodHandle sample;
    private final Path staging;
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();
    private boolean closed;

    private RustTerrainComputer(Arena lifetime, MethodHandle sample, Path staging) {
        this.lifetime = lifetime;
        this.sample = sample;
        this.staging = staging;
    }

    /** Does not load anything unless native access is explicitly enabled for this module. */
    public static Load tryLoad(Path source, String expectedSha256) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(expectedSha256);
        if (!RustTerrainComputer.class.getModule().isNativeAccessEnabled()) {
            return failed("Native access disabled");
        }
        byte[] expected;
        try {
            expected = HexFormat.of().parseHex(expectedSha256);
            if (expected.length != 32) {
                return failed("Invalid SHA-256 digest");
            }
        } catch (IllegalArgumentException invalid) {
            return failed("Invalid SHA-256 digest");
        }
        Arena arena = null;
        Path staging = null;
        try {
            long length = Files.size(source);
            if (!Files.isRegularFile(source) || length < 1 || length > MAX_LIBRARY_SIZE) {
                return failed("Invalid native binary size or type");
            }
            staging = Files.createTempDirectory("meteor-compute-native-");
            // Hash exactly the bytes copied to a private directory, then load that copy.
            Path staged = staging.resolve(System.mapLibraryName("meteor_compute_rust"));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(source);
                var out = Files.newOutputStream(staged, StandardOpenOption.CREATE_NEW)) {
                byte[] buffer = new byte[64 * 1024];
                long count = 0;
                for (int size; (size = in.read(buffer)) != -1;) {
                    count += size;
                    if (count > MAX_LIBRARY_SIZE) {
                        throw new IOException("Binary too large");
                    }
                    digest.update(buffer, 0, size);
                    out.write(buffer, 0, size);
                }
                if (count != length || !MessageDigest.isEqual(digest.digest(), expected)) {
                    throw new IOException("Native binary digest mismatch");
                }
            }
            arena = Arena.ofShared();
            var lookup = SymbolLookup.libraryLookup(staged, arena);
            var linker = Linker.nativeLinker();
            var abi = linker.downcallHandle(
                lookup.findOrThrow("meteor_compute_abi_version"),
                FunctionDescriptor.of(I32)
            );
            int version = (int) abi.invokeExact();
            if (version != TerrainSpec.ABI_VERSION) {
                throw new IllegalArgumentException("Unsupported native ABI version " + version);
            }
            var sample = linker.downcallHandle(lookup.findOrThrow("meteor_terrain_sample_v1"), SAMPLE);
            return new Load(
                Optional.of(new RustTerrainComputer(arena, sample, staging)),
                "Rust terrain ABI v1"
            );
        } catch (Throwable failure) {
            if (arena != null) {
                arena.close();
            }
            removeStaging(staging);
            // Propagate serious JVM failures, not optional native selection failures.
            if (failure instanceof Error error && !(error instanceof LinkageError)) {
                throw error;
            }
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return failed(
                "Native engine unavailable: "
                    + failure.getClass().getSimpleName()
                    + ": "
                    + failure.getMessage()
            );
        }
    }

    private static Load failed(String detail) {
        return new Load(Optional.empty(), detail);
    }

    private static void removeStaging(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path.resolve(System.mapLibraryName("meteor_compute_rust")));
            Files.deleteIfExists(path);
        } catch (IOException cleanup) {
            // Windows may retain a mapped file. Arrange a best-effort JVM-exit removal in order.
            path.toFile().deleteOnExit();
            path.resolve(System.mapLibraryName("meteor_compute_rust")).toFile().deleteOnExit();
        }
    }

    @Override
    public String name() {
        return "rust-terrain-v1";
    }

    @Override
    public TerrainResult sample(TerrainBatch batch) {
        Objects.requireNonNull(batch);
        lock.readLock().lock();
        try {
            if (closed) {
                throw new ComputeUnavailableException("Native terrain engine closed");
            }
            if (batch.size() == 0) {
                return new TerrainResult(batch, new int[0]);
            }
            try (Arena call = Arena.ofConfined()) {
                var coords = call.allocateFrom(I32, batch.coordinates());
                var output = call.allocate(I32, batch.size());
                var spec = batch.spec();
                int status;
                try {
                    status = (int) sample.invokeExact(
                        spec.seed(),
                        spec.cellSize(),
                        spec.minHeight(),
                        spec.maxHeight(),
                        coords,
                        batch.size(),
                        output,
                        batch.size()
                    );
                } catch (RuntimeException failure) {
                    throw failure;
                } catch (Error error) {
                    throw error;
                } catch (Throwable failure) {
                    throw new IllegalStateException("Unexpected FFM linkage failure", failure);
                }
                if (status != 0) {
                    throw new ComputeUnavailableException(
                        "Native terrain returned status " + status
                    );
                }
                return new TerrainResult(batch, output.toArray(I32));
            }
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public void close() {
        lock.writeLock().lock();
        try {
            if (closed) {
                return;
            }
            closed = true;
            lifetime.close();
            removeStaging(staging);
        } finally {
            lock.writeLock().unlock();
        }
    }
}
