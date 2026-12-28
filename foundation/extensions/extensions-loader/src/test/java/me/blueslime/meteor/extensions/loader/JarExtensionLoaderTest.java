package me.blueslime.meteor.extensions.loader;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.extensions.api.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.*;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.jar.Manifest;
import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.extensions.loader.JarFixtures.*;

@Timeout(30)
class JarExtensionLoaderTest {
    @TempDir
    Path root;
    static final NamespacedKey ID = NamespacedKey.parse("demo:main");
    static final MeteorVersion METEOR = MeteorVersion.parse("4.0.0-SNAPSHOT");
    static final ClassLoader PARENT = Extension.class.getClassLoader();

    JarExtensionLoader engine() {
        return new JarExtensionLoader(root.resolve("staging"), LoaderLimits.defaults());
    }

    LoadEnvironment environment(List<ClassProvider> providers, List<String> fallbacks) {
        return new LoadEnvironment("standalone", METEOR, PARENT, Set.of(), providers, fallbacks);
    }

    Object value(Extension extension) throws Exception {
        return extension.getClass().getMethod("value").invoke(extension);
    }

    long stagedCount() throws IOException {
        var staging = root.resolve("staging");
        if (!Files.exists(staging)) {
            return 0;
        }
        try (var files = Files.list(staging)) {
            return files.count();
        }
    }

    @AfterEach
    void clearMarker() {
        System.clearProperty("meteor.fixture.init");
    }

    @Test
    void replacesSameIncomingNameAndReopensKnownGoodWithFreshClassIdentity() throws Exception {
        var engine = engine();
        Path incoming = modern(root, "live.jar", "1.0.0", "v1");
        var first = engine.stage(incoming);
        assertNull(System.getProperty("meteor.fixture.init"));
        try (first) {
            Class<?> firstType;
            try (var v1 = engine.open(first, LoadEnvironment.standalone(METEOR));
                var lease1 = v1.acquire(ID)) {
                assertNull(
                    System.getProperty("meteor.fixture.init"),
                    "Preflight initialized entrypoint"
                );
                firstType = lease1.type();
                var old = lease1.instantiate();
                assertEquals("v1", value(old));
                assertSame(Extension.class, firstType.getInterfaces()[0]);
                assertEquals("v1", System.getProperty("meteor.fixture.init"));
                Path replacement = modern(root, "candidate.jar", "1.1.0", "v2");
                Files.move(replacement, incoming, StandardCopyOption.REPLACE_EXISTING);
                try (var second = engine.stage(incoming);
                    var v2 = engine.open(second, LoadEnvironment.standalone(METEOR));
                    var lease2 = v2.acquire(ID)) {
                    assertNotEquals(first.fingerprint(), second.fingerprint());
                    assertNotEquals(v1.generation(), v2.generation());
                    assertNotSame(firstType, lease2.type());
                    assertNotSame(
                        v1.classLoader().loadClass("fixture.Helper"),
                        v2.classLoader().loadClass("fixture.Helper")
                    );
                    assertEquals("v1", value(old));
                    assertEquals("v2", value(lease2.instantiate()));
                    assertSame(Extension.class, lease2.type().getInterfaces()[0]);
                }
                assertEquals(1, first.openGenerations());
            }
            assertEquals(0, first.openGenerations());
            try (var restored = engine.open(first, LoadEnvironment.standalone(METEOR));
                var lease = restored.acquire(ID)) {
                assertNotSame(firstType, lease.type());
                assertEquals("v1", value(lease.instantiate()));
            }
        }
        assertTrue(Files.exists(incoming), "Never delete incoming artifact");
        assertEquals(0, stagedCount());
    }

    @Test
    void wrongEntrypointClosesFailedGenerationAndLeavesArtifactUsable() throws Exception {
        var spec = spec("1.0.0", "fixture.Main", List.of(), List.of());
        var entries = classes(
            compile(
                root,
                Map.of("fixture.Main", "package fixture; public class Main {}")
            )
        );
        entries.put(
            ExtensionDescriptorCodec.RESOURCE,
            ExtensionDescriptorCodec.encode(List.of(spec))
        );
        try (var artifact = engine().stage(write(root.resolve("bad.jar"), entries, null))) {
            var ex = assertThrows(
                ExtensionLoadException.class,
                () -> engine().open(artifact, LoadEnvironment.standalone(METEOR))
            );
            assertEquals(ExtensionLoadException.Reason.LINKAGE, ex.reason());
            assertEquals(0, artifact.openGenerations());
        }
    }

    @Test
    void sharedJarMultipleEntrypointsAndCloseRequiresAllLeases() throws Exception {
        var specs = List.of(
            spec("1.0.0", "fixture.Main", List.of(), List.of()),
            ExtensionDescriptor.simple(
                MeteorIdentity.of("demo:other", "1.0.0"),
                "fixture.Other"
            )
        );
        var entries = modernEntries(root, "v1", specs.getFirst(), "");
        entries.putAll(
            classes(
                compile(
                    root,
                    Map.of(
                        "fixture.Other",
                        """
                            package fixture; import me.blueslime.meteor.extensions.api.*;
                            public class Other implements Extension { public void start(ExtensionContext context) {} }
                            """
                    )
                )
            )
        );
        entries.put(ExtensionDescriptorCodec.RESOURCE, ExtensionDescriptorCodec.encode(specs));
        var engine = engine();
        try (var artifact = engine.stage(write(root.resolve("many.jar"), entries, null))) {
            var generation = engine.open(artifact, LoadEnvironment.standalone(METEOR));
            var a = generation.acquire(ID);
            var b = generation.acquire(NamespacedKey.parse("demo:other"));
            var raw = (ExtensionClassLoader) generation.classLoader();
            assertSame(a.type().getClassLoader(), b.type().getClassLoader());
            assertThrows(IllegalStateException.class, () -> generation.acquire(ID));
            assertThrows(IllegalStateException.class, generation::close);
            assertFalse(raw.isClosed());
            assertThrows(ExtensionLoadException.class, () -> generation.acquire(ID));
            a.close();
            assertEquals(1, generation.activeLeases());
            assertFalse(raw.isClosed());
            assertThrows(IllegalStateException.class, generation::close);
            b.close();
            generation.close();
            generation.close();
            assertTrue(raw.isClosed());
            assertTrue(generation.isClosed());
            assertThrows(ClassNotFoundException.class, () -> raw.loadClass("fixture.Main"));
            assertThrows(ExtensionLoadException.class, a::type);
        }
        assertEquals(0, stagedCount());
    }

    @Test
    void stagedArtifactCannotDeleteUntilEveryGenerationIsClosed() throws Exception {
        var engine = engine();
        var artifact = engine.stage(modern(root, "live.jar", "1.0.0", "v1"));
        var one = engine.open(artifact, LoadEnvironment.standalone(METEOR));
        var two = engine.open(artifact, LoadEnvironment.standalone(METEOR));
        assertEquals(2, artifact.openGenerations());
        assertThrows(IllegalStateException.class, artifact::close);
        assertTrue(Files.exists(artifact.path()));
        assertThrows(
            ExtensionLoadException.class,
            () -> engine.open(artifact, LoadEnvironment.standalone(METEOR))
        );
        one.close();
        assertThrows(IllegalStateException.class, artifact::close);
        two.close();
        artifact.close();
        assertTrue(artifact.isClosed());
        assertFalse(Files.exists(artifact.path()));
    }

    @Test
    void tcclRestoresOnSuccessFailureAndActiveCallbackBlocksLeaseClose() throws Exception {
        var engine = engine();
        try (var artifact = engine.stage(modern(root, "live.jar", "1.0.0", "v1"));
            var generation = engine.open(artifact, LoadEnvironment.standalone(METEOR));
            var lease = generation.acquire(ID);
            var caller = Executors.newVirtualThreadPerTaskExecutor()) {
            var previous = Thread.currentThread().getContextClassLoader();
            var expected = generation.classLoader();
            assertSame(
                expected,
                lease.withContext(() -> Thread.currentThread().getContextClassLoader())
            );
            assertSame(previous, Thread.currentThread().getContextClassLoader());
            var cause = new IOException("callback");
            assertSame(
                cause,
                assertThrows(
                    IOException.class,
                    () -> lease.withContext(
                        () -> {
                            throw cause;
                        }
                    )
                )
            );
            assertSame(previous, Thread.currentThread().getContextClassLoader());
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var pending = caller.submit(
                () -> lease.withContext(
                    () -> {
                        entered.countDown();
                        assertTrue(release.await(5, TimeUnit.SECONDS));
                        return Thread.currentThread()
                            .getContextClassLoader();
                    }
                )
            );
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertThrows(IllegalStateException.class, lease::close);
                assertThrows(IllegalStateException.class, generation::close);
            } finally {
                release.countDown();
            }
            assertSame(expected, pending.get(5, TimeUnit.SECONDS));
            lease.close();
            generation.close();
        }
    }

    Path hostJar(String filename, String value) throws Exception {
        var entries = classes(
            compile(
                root,
                Map.of(
                    "host.api.Shared",
                    "package host.api; public class Shared { public static String value(){return \""
                        + value
                        + "\";} }",
                    "host.internal.Secret",
                    "package host.internal; public class Secret {}",
                    "host.api.Signal",
                    "package host.api; public interface Signal { String value(); }"
                )
            )
        );
        entries.put("host/api/shared.txt", value.getBytes(StandardCharsets.UTF_8));
        entries.put("host/internal/private.txt", new byte[] { 42 });
        return write(root.resolve(filename), entries, null);
    }

    @Test
    void explicitHostImportsPreserveCanonicalIdentityAndResourcesWithoutOpeningPrivatePackages()
        throws Exception {
        var host = hostJar("provider.jar", "host");
        try (var provider = new URLClassLoader(new java.net.URL[] { host.toUri().toURL() }, PARENT)) {
            var dependency = new HostDependency("Vault", false, Set.of("host.api"));
            var spec = spec("1.0.0", "fixture.Main", List.of(dependency), List.of());
            var entries = modernEntries(
                root,
                "v1",
                spec,
                "public Class<?> shared(){ return host.api.Shared.class; }",
                host
            );
            var environment = environment(
                List.of(
                    ClassProvider.host(
                        "Vault",
                        provider,
                        Set.of("host.api", "host.internal")
                    )
                ),
                List.of()
            );
            var engine = engine();
            try (var artifact = engine.stage(write(root.resolve("live.jar"), entries, null));
                var generation = engine.open(artifact, environment);
                var lease = generation.acquire(ID)) {
                var instance = lease.instantiate();
                var loaded = generation.classLoader();
                assertSame(
                    provider.loadClass("host.api.Shared"),
                    instance.getClass().getMethod("shared").invoke(instance)
                );
                assertThrows(
                    ClassNotFoundException.class,
                    () -> loaded.loadClass("host.internal.Secret")
                );
                assertNull(loaded.getResource("host/internal/private.txt"));
                try (var input = loaded.getResourceAsStream("host/api/shared.txt")) {
                    assertEquals("host", new String(input.readAllBytes(), StandardCharsets.UTF_8));
                }
            }
            assertNotNull(
                provider.getResource("host/internal/private.txt"),
                "Borrowed provider must remain open"
            );
        }
    }

    @Test
    void requiredOptionalVersionAndUndeclaredProvidersAreChecked() throws Exception {
        var host = hostJar("provider.jar", "host");
        try (var provider = new URLClassLoader(new java.net.URL[] { host.toUri().toURL() }, PARENT)) {
            var engine = engine();
            var required = spec(
                "1.0.0",
                "fixture.Main",
                List.of(new HostDependency("Vault", false, Set.of("host.api"))),
                List.of()
            );
            try (var artifact = engine.stage(
                write(
                    root.resolve("required.jar"),
                    modernEntries(root, "v1", required, ""),
                    null
                )
            )) {
                assertEquals(
                    ExtensionLoadException.Reason.MISSING_DEPENDENCY,
                    assertThrows(
                        ExtensionLoadException.class,
                        () -> engine.open(
                            artifact,
                            LoadEnvironment.standalone(METEOR)
                        )
                    )
                        .reason()
                );
                var notExported = environment(
                    List.of(
                        ClassProvider.host(
                            "Vault",
                            provider,
                            Set.of("host.internal")
                        )
                    ),
                    List.of()
                );
                assertEquals(
                    ExtensionLoadException.Reason.INCOMPATIBLE_DEPENDENCY,
                    assertThrows(
                        ExtensionLoadException.class,
                        () -> engine.open(artifact, notExported)
                    )
                        .reason()
                );
                assertEquals(0, artifact.openGenerations());
            }
            var optional = spec(
                "1.0.0",
                "fixture.Main",
                List.of(new HostDependency("Vault", true, Set.of("host.api"))),
                List.of()
            );
            try (var artifact = engine.stage(
                write(
                    root.resolve("optional.jar"),
                    modernEntries(root, "v1", optional, ""),
                    null
                )
            );
                var generation = engine.open(artifact, LoadEnvironment.standalone(METEOR))) {
                assertThrows(
                    ClassNotFoundException.class,
                    () -> generation.classLoader().loadClass("host.api.Shared")
                );
            }
            var dep = new ExtensionDependency(
                NamespacedKey.parse("demo:base"),
                VersionRange.parse("[1.0.0,2.0.0)"),
                false,
                Set.of("host.api")
            );
            var extension = spec("1.0.0", "fixture.Main", List.of(), List.of(dep));
            try (var artifact = engine.stage(
                write(
                    root.resolve("dep.jar"),
                    modernEntries(root, "v1", extension, ""),
                    null
                )
            )) {
                var bad = environment(
                    List.of(
                        ClassProvider.extension(
                            dep.id(),
                            MeteorVersion.parse("2.0.0"),
                            provider,
                            Set.of("host.api")
                        )
                    ),
                    List.of()
                );
                assertEquals(
                    ExtensionLoadException.Reason.INCOMPATIBLE_DEPENDENCY,
                    assertThrows(ExtensionLoadException.class, () -> engine.open(artifact, bad))
                        .reason()
                );
                var good = environment(
                    List.of(
                        ClassProvider.extension(
                            dep.id(),
                            MeteorVersion.parse("1.1.0"),
                            provider,
                            Set.of("host.api")
                        )
                    ),
                    List.of()
                );
                try (var generation = engine.open(artifact, good)) {
                    assertSame(
                        provider.loadClass("host.api.Shared"),
                        generation.classLoader().loadClass("host.api.Shared")
                    );
                }
            }
            var unrelated = environment(
                List.of(ClassProvider.host("Vault", provider, Set.of("host.api"))),
                List.of("Vault")
            );
            try (var artifact = engine.stage(modern(root, "strict.jar", "1.0.0", "v1"));
                var generation = engine.open(artifact, unrelated)) {
                assertThrows(
                    ClassNotFoundException.class,
                    () -> generation.classLoader().loadClass("host.api.Shared")
                );
            }
        }
    }

    @Test
    void rejectsAmbiguousImportsAndBundledCanonicalOrAbsentOptionalClasses() throws Exception {
        var host = hostJar("provider.jar", "host");
        try (var p1 = new URLClassLoader(new java.net.URL[] { host.toUri().toURL() }, PARENT);
            var p2 = new URLClassLoader(new java.net.URL[] { host.toUri().toURL() }, PARENT)) {
            var engine = engine();
            var spec = spec(
                "1.0.0",
                "fixture.Main",
                List.of(
                    new HostDependency("One", false, Set.of("host.api")),
                    new HostDependency("Two", false, Set.of("host.api.nested"))
                ),
                List.of()
            );
            var env = environment(
                List.of(
                    ClassProvider.host("One", p1, Set.of("host.api")),
                    ClassProvider.host("Two", p2, Set.of("host.api.nested"))
                ),
                List.of()
            );
            try (var artifact = engine.stage(
                write(
                    root.resolve("ambiguous.jar"),
                    modernEntries(root, "v1", spec, ""),
                    null
                )
            )) {
                assertEquals(
                    ExtensionLoadException.Reason.ROUTE_CONFLICT,
                    assertThrows(ExtensionLoadException.class, () -> engine.open(artifact, env))
                        .reason()
                );
            }
            var entries = modernEntries(
                root,
                "v1",
                spec("1.0.0", "fixture.Main", List.of(), List.of()),
                ""
            );
            entries.put("me/blueslime/meteor/extensions/api/Extension.class", new byte[] { 1, 2, 3 });
            try (var artifact = engine.stage(write(root.resolve("shaded.jar"), entries, null))) {
                assertEquals(
                    ExtensionLoadException.Reason.ROUTE_CONFLICT,
                    assertThrows(
                        ExtensionLoadException.class,
                        () -> engine.open(
                            artifact,
                            LoadEnvironment.standalone(METEOR)
                        )
                    )
                        .reason()
                );
            }
            var legacyContainer = modernEntries(
                root,
                "v1",
                spec("1.0.0", "fixture.Main", List.of(), List.of()),
                ""
            );
            legacyContainer.put(
                "me/blueslime/meteor/implementation/data/Implement.class",
                new byte[] { 1, 2, 3 }
            );
            try (var artifact = engine.stage(
                write(root.resolve("shaded-implements.jar"), legacyContainer, null)
            )) {
                assertEquals(
                    ExtensionLoadException.Reason.ROUTE_CONFLICT,
                    assertThrows(
                        ExtensionLoadException.class,
                        () -> engine.open(
                            artifact,
                            LoadEnvironment.standalone(METEOR)
                        )
                    )
                        .reason()
                );
            }
            for (String canonical : List.of("serialization/api/DataValue", "configuration/api/ConfigKey")) {
                var shadedData = modernEntries(
                    root,
                    "v1",
                    spec("1.0.0", "fixture.Main", List.of(), List.of()),
                    ""
                );
                shadedData.put("me/blueslime/meteor/" + canonical + ".class", new byte[] { 1, 2, 3 });
                try (var artifact = engine.stage(write(root.resolve("shaded-data.jar"), shadedData, null))) {
                    assertEquals(
                        ExtensionLoadException.Reason.ROUTE_CONFLICT,
                        assertThrows(
                            ExtensionLoadException.class,
                            () -> engine.open(
                                artifact,
                                LoadEnvironment.standalone(METEOR)
                            )
                        )
                            .reason()
                    );
                }
            }
            var optional = spec(
                "1.0.0",
                "fixture.Main",
                List.of(new HostDependency("Missing", true, Set.of("host.api"))),
                List.of()
            );
            var duplicate = modernEntries(root, "v1", optional, "");
            duplicate.put("host/api/Fake.class", new byte[] { 1, 2 });
            try (var artifact = engine.stage(write(root.resolve("optional-shaded.jar"), duplicate, null))) {
                assertEquals(
                    ExtensionLoadException.Reason.ROUTE_CONFLICT,
                    assertThrows(
                        ExtensionLoadException.class,
                        () -> engine.open(
                            artifact,
                            LoadEnvironment.standalone(METEOR)
                        )
                    )
                        .reason()
                );
            }
        }
    }

    @Test
    void legacyDiscoveryPreservesRawMetadataWithoutLoadingEvenMissingSuperclass() throws Exception {
        var sources = Map.of(
            "legacy.Old",
            """
                package legacy;
                import me.blueslime.meteor.modules.api.api.module.Module;
                @Module(id="OldPlugin",name="Old Name",version="2.4",authors={"Justin","Other"},description="Old",
                    dependencies={"Core"},bukkitDependencies={"Vault"},folderName="old-data",priority=3,platform="PAPER")
                public class Old extends Absent { static { System.setProperty("meteor.fixture.init","legacy"); } }
                """,
            "legacy.Absent",
            "package legacy; public class Absent {}"
        );
        var entries = classes(compile(root, sources));
        entries.remove("legacy/Absent.class");
        try (var artifact = engine().stage(write(root.resolve("legacy.jar"), entries, null))) {
            assertTrue(artifact.inspection().isLegacy());
            var spec = artifact.inspection().legacy().getFirst();
            assertEquals("OldPlugin", spec.id());
            assertEquals("2.4", spec.version());
            assertEquals(List.of("Core"), spec.dependencies());
            assertEquals(List.of("Vault"), spec.bukkitDependencies());
            assertEquals(List.of("Justin", "Other"), spec.authors());
            assertEquals(3, spec.priority());
            assertEquals("old-data", spec.folderName());
            assertNull(System.getProperty("meteor.fixture.init"));
            assertEquals(
                ExtensionLoadException.Reason.MISSING_DEPENDENCY,
                assertThrows(
                    ExtensionLoadException.class,
                    () -> engine().open(
                        artifact,
                        LoadEnvironment.standalone(METEOR)
                    )
                )
                    .reason()
            );
        }
    }

    @Test
    void legacyAllowlistedFallbackIsExplicitAndRejectsDistinctClassIdentityAmbiguity()
        throws Exception {
        var entries = classes(
            compile(
                root,
                Map.of(
                    "legacy.Old",
                    """
                        package legacy;
                        import me.blueslime.meteor.modules.api.api.module.Module;
                        import me.blueslime.meteor.modules.api.api.PlatformModule;
                        @Module(id="Old") public class Old extends PlatformModule {}
                        """
                )
            )
        );
        var engine = engine();
        Path legacy = write(root.resolve("legacy.jar"), entries, null);
        Path first = hostJar("one.jar", "one");
        Path second = hostJar("two.jar", "two");
        try (var p1 = new URLClassLoader(new java.net.URL[] { first.toUri().toURL() }, PARENT);
            var p2 = new URLClassLoader(new java.net.URL[] { second.toUri().toURL() }, PARENT);
            var artifact = engine.stage(legacy)) {
            var providers = List.of(
                ClassProvider.host("One", p1, Set.of("host.api")),
                ClassProvider.host("Two", p2, Set.of("host.api"))
            );
            try (var generation = engine.open(artifact, environment(providers, List.of()));
                var lease = generation.acquireLegacy("Old")) {
                assertTrue(lease.legacy());
                assertThrows(IllegalStateException.class, lease::instantiate);
                assertThrows(
                    ClassNotFoundException.class,
                    () -> generation.classLoader().loadClass("host.api.Shared")
                );
            }
            try (var generation = engine.open(artifact, environment(providers, List.of("One")))) {
                assertSame(
                    p1.loadClass("host.api.Shared"),
                    generation.classLoader().loadClass("host.api.Shared")
                );
            }
            try (var generation = engine.open(artifact, environment(providers, List.of("One", "Two")))) {
                assertThrows(
                    LinkageError.class,
                    () -> generation.classLoader().loadClass("host.api.Shared")
                );
                assertThrows(
                    UncheckedIOException.class,
                    () -> generation.classLoader().getResource("host/api/shared.txt")
                );
            }
        }
    }

    @Test
    void rejectsCorruptUnsafeOversizedAndExternallyLinkedArchivesWithoutLeavingStaging()
        throws Exception {
        var engine = engine();
        Path corrupt = root.resolve("corrupt.jar");
        Files.writeString(corrupt, "not a jar");
        assertThrows(IOException.class, () -> engine.stage(corrupt));
        assertEquals(0, stagedCount());
        var spec = spec("1.0.0", "fixture.Main", List.of(), List.of());
        var entries = modernEntries(root, "v1", spec, "");
        entries.put("../outside", new byte[] { 42 });
        assertThrows(
            IOException.class,
            () -> engine.stage(write(root.resolve("unsafe.jar"), entries, null))
        );
        entries.remove("../outside");
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Class-Path", "other.jar");
        assertThrows(
            IOException.class,
            () -> engine.stage(write(root.resolve("external.jar"), entries, manifest))
        );
        entries.put("large.bin", new byte[4096]);
        Path oversized = write(root.resolve("large.jar"), entries, null);
        var limited = new JarExtensionLoader(
            root.resolve("staging"),
            new LoaderLimits(1_000_000, 1_000_000, 3000, 100, 1000, 3000, 10)
        );
        assertThrows(IOException.class, () -> limited.stage(oversized));
        assertEquals(0, stagedCount());
    }

    @Test
    void changedStagedBytesAreRejectedBeforeFreshLoaderOpens() throws Exception {
        var engine = engine();
        try (var artifact = engine.stage(modern(root, "live.jar", "1.0.0", "v1"))) {
            Files.writeString(artifact.path(), "tampered", StandardOpenOption.APPEND);
            assertEquals(
                ExtensionLoadException.Reason.INVALID_ARTIFACT,
                assertThrows(
                    ExtensionLoadException.class,
                    () -> engine.open(artifact, LoadEnvironment.standalone(METEOR))
                )
                    .reason()
            );
            assertEquals(0, artifact.openGenerations());
        }
    }

    @Test
    void multiReleaseEntrypointUsesJava25EffectiveClass() throws Exception {
        var spec = spec("1.0.0", "fixture.Main", List.of(), List.of());
        var base = modernEntries(root, "base", spec, "");
        var override = modernEntries(root, "java25", spec, "");
        base.put("META-INF/versions/25/fixture/Main.class", override.get("fixture/Main.class"));
        base.put("META-INF/versions/25/fixture/Helper.class", override.get("fixture/Helper.class"));
        var manifest = new Manifest();
        manifest.getMainAttributes().putValue("Manifest-Version", "1.0");
        manifest.getMainAttributes().putValue("Multi-Release", "true");
        var engine = engine();
        try (var artifact = engine.stage(write(root.resolve("multi.jar"), base, manifest));
            var generation = engine.open(artifact, LoadEnvironment.standalone(METEOR));
            var lease = generation.acquire(ID)) {
            assertEquals("java25", value(lease.instantiate()));
        }
    }

    @Test
    void unannotatedLegacySubclassUsesLegacyDefaultsWithoutClassInitialization() throws Exception {
        var entries = classes(
            compile(
                root,
                Map.of(
                    "legacy.Intermediate",
                    """
                        package legacy;
                        public abstract class Intermediate extends me.blueslime.meteor.modules.api.api.PlatformModule {}
                        """,
                    "legacy.Implicit",
                    """
                        package legacy;
                        class Implicit extends Intermediate {
                            static { System.setProperty("meteor.fixture.init", "implicit"); }
                        }
                        """
                )
            )
        );
        var engine = engine();
        try (var artifact = engine.stage(write(root.resolve("implicit.jar"), entries, null));
            var generation = engine.open(artifact, LoadEnvironment.standalone(METEOR));
            var lease = generation.acquireLegacy("Implicit")) {
            var spec = artifact.inspection().legacy().getFirst();
            assertFalse(spec.annotated());
            assertEquals("Implicit", spec.folderName());
            assertEquals("1.0.0", spec.version());
            assertEquals("legacy.Implicit", lease.type().getName());
            assertNull(System.getProperty("meteor.fixture.init"));
        }
    }

    @Test
    void incompatibleMeteorOrPlatformIsRejectedBeforeEntrypointInitialization() throws Exception {
        var spec = new ExtensionDescriptor(
            MeteorIdentity.of("demo:main", "1.0.0"),
            "fixture.Main",
            VersionRange.parse("[5.0.0,)"),
            0,
            Set.of("paper"),
            Set.of(),
            List.of(),
            List.of(),
            List.of(),
            "",
            "",
            ReloadPolicy.HOT_RELOAD
        );
        var engine = engine();
        try (var artifact = engine.stage(
            write(
                root.resolve("future.jar"),
                modernEntries(root, "v1", spec, ""),
                null
            )
        )) {
            var badVersion = new LoadEnvironment("paper", METEOR, PARENT, Set.of(), List.of(), List.of());
            var badPlatform = new LoadEnvironment(
                "standalone",
                MeteorVersion.parse("5.0.0"),
                PARENT,
                Set.of(),
                List.of(),
                List.of()
            );
            for (var environment : List.of(badVersion, badPlatform)) {
                assertEquals(
                    ExtensionLoadException.Reason.INCOMPATIBLE_DEPENDENCY,
                    assertThrows(
                        ExtensionLoadException.class,
                        () -> engine.open(artifact, environment)
                    )
                        .reason()
                );
            }
            assertNull(System.getProperty("meteor.fixture.init"));
            assertEquals(0, artifact.openGenerations());
        }
    }

    @Test
    void indexedDiscoveryDoesNotParseUnrelatedClassFilesAndRejectsDuplicateZipEntries()
        throws Exception {
        var entries = modernEntries(root, "v1", spec("1.0.0", "fixture.Main", List.of(), List.of()), "");
        entries.put("unused/Broken.class", new byte[] { 1, 2, 3 });
        var engine = engine();
        try (var artifact = engine.stage(write(root.resolve("indexed.jar"), entries, null));
            var generation = engine.open(artifact, LoadEnvironment.standalone(METEOR))) {
            assertTrue(artifact.inspection().effectiveClasses().contains("unused.Broken"));
            assertThrows(
                ClassFormatError.class,
                () -> generation.classLoader().loadClass("unused.Broken")
            );
        }
        entries.put("duplicate-a.txt", new byte[] { 1 });
        entries.put("duplicate-b.txt", new byte[] { 2 });
        var duplicate = write(root.resolve("duplicate.jar"), entries, null);
        byte[] bytes = Files.readAllBytes(duplicate);
        byte[] name = "duplicate-b.txt".getBytes(StandardCharsets.UTF_8);
        int replacements = 0;
        for (int i = 0; i <= bytes.length - name.length; i++) {
            if (Arrays.equals(bytes, i, i + name.length, name, 0, name.length)) {
                bytes[i + "duplicate-".length()] = 'a';
                replacements++;
            }
        }
        assertEquals(2, replacements); // local header and central directory
        Files.write(duplicate, bytes);
        assertThrows(IOException.class, () -> engine.stage(duplicate));
        assertEquals(0, stagedCount());
    }

    @Test
    void localServiceProviderAndOwnedResourceStreamWorkAcrossLoaderBoundary() throws Exception {
        var host = hostJar("provider.jar", "host");
        try (var provider = new URLClassLoader(new java.net.URL[] { host.toUri().toURL() }, PARENT)) {
            var spec = spec(
                "1.0.0",
                "fixture.Main",
                List.of(new HostDependency("Host", false, Set.of("host.api"))),
                List.of()
            );
            var entries = modernEntries(root, "v1", spec, "", host);
            entries.putAll(
                classes(
                    compile(
                        root,
                        Map.of(
                            "fixture.SignalImpl",
                            """
                                package fixture; public class SignalImpl implements host.api.Signal {
                                    public String value(){ return "signal"; }
                                }
                                """
                        ),
                        host
                    )
                )
            );
            entries.put(
                "META-INF/services/host.api.Signal",
                "fixture.SignalImpl\n".getBytes(StandardCharsets.UTF_8)
            );
            var engine = engine();
            try (var artifact = engine.stage(write(root.resolve("service.jar"), entries, null))) {
                var generation = engine.open(
                    artifact,
                    environment(
                        List.of(
                            ClassProvider.host(
                                "Host",
                                provider,
                                Set.of("host.api")
                            )
                        ),
                        List.of()
                    )
                );
                var raw = generation.classLoader();
                var lease = generation.acquire(ID);
                var signal = provider.loadClass("host.api.Signal");
                var service = lease.withContext(
                    () -> ServiceLoader.load(signal).findFirst().orElseThrow()
                );
                assertEquals("signal", signal.getMethod("value").invoke(service));
                var stream = raw.getResourceAsStream("fixture/message.txt");
                assertNotNull(stream);
                assertEquals('v', stream.read());
                lease.close();
                generation.close();
                assertThrows(IOException.class, stream::read);
                assertNull(raw.getResource("fixture/message.txt"));
            }
        }
    }
}
