package me.blueslime.meteor.quality.integration;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.TaskLimits;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.codec.*;
import me.blueslime.meteor.storage.interfaces.StorageObject;
import me.blueslime.meteor.storage.migration.*;
import me.blueslime.meteor.storage.mongodb.MongoStorage;
import me.blueslime.meteor.storage.mariadb.MariaDbStorage;
import me.blueslime.meteor.storage.mysql.MySqlStorage;
import me.blueslime.meteor.storage.postgresql.PostgreSqlStorage;
import me.blueslime.meteor.storage.sqlite.SqliteStorage;
import me.blueslime.meteor.storage.valkey.ValkeyStorage;
import me.blueslime.meteor.storage.yaml.YamlDocumentStore;
import me.blueslime.meteor.storage.processor.StorageModelProcessor;
import me.blueslime.meteor.storage.runtime.*;
import me.blueslime.meteor.valkey.client.ValkeyClient;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import javax.tools.ToolProvider;
import java.io.*;
import java.math.BigInteger;
import java.net.URLClassLoader;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Actual persistence with the modern generated/reflection model, plus real v3 mapper output. */
class MapperPersistenceIT {
    @TempDir
    static Path compilation;
    private static URLClassLoader loader;
    private static Class<StorageObject> model;
    private static StorageCodec<StorageObject, String> generated, reflective;
    private static MigrationPlan legacy;
    private static final String RUN = UUID.randomUUID().toString().replace("-", "");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final StorageLimits LIMITS = StorageLimits.defaults();

    @BeforeAll
    static void compileGeneratedModel() throws Exception {
        var source = compilation.resolve("MapperAccount.java");
        var output = Files.createDirectory(compilation.resolve("classes"));
        Files.writeString(
            source,
            """
                package live;
                import java.util.*;
                import java.math.BigInteger;
                import me.blueslime.meteor.storage.api.UniquePolicy;
                import me.blueslime.meteor.storage.interfaces.*;
                @StorageCodecModel(collection="test:mapper/%s")
                public record MapperAccount(@StorageIdentifier String id,
                    @StorageKey(unique=UniquePolicy.ALIAS) String alias,long sequence,byte[] binary,
                    Map<String,Integer> counts,List<String> tags,
                    @StorageKey(optional=true,indexedPaths={"name"}) Profile profile,
                    @StorageKey(optional=true,indexElements=true) int[] scores,
                    @StorageKey(optional=true) Map<Integer,List<Profile>> history,
                    @StorageKey(optional=true) BigInteger large,
                    @StorageKey(optional=true) ArrayList<String> notes,
                    @StorageKey(optional=true) Optional<String> optional) implements StorageObject {
                    public record Profile(String name,int level){}
                }
                """
                .formatted(RUN)
        );
        var paths = new LinkedHashSet<String>();
        for (var cls : List.of(
            StorageObject.class,
            StorageCodec.class,
            StorageModelProcessor.class,
            DataValue.class,
            NamespacedKey.class
        )) {
            paths.add(
                Path.of(cls.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toString()
            );
        }
        String cp = String.join(File.pathSeparator, paths);
        var messages = new ByteArrayOutputStream();
        assertEquals(
            0,
            ToolProvider.getSystemJavaCompiler()
                .run(
                    null,
                    messages,
                    messages,
                    "--release",
                    "25",
                    "-parameters",
                    "-cp",
                    cp,
                    "-processorpath",
                    cp,
                    "-processor",
                    StorageModelProcessor.class.getName(),
                    "-d",
                    output.toString(),
                    source.toString()
                ),
            messages.toString()
        );
        loader = new URLClassLoader(
            new java.net.URL[] { output.toUri().toURL() },
            MapperPersistenceIT.class.getClassLoader()
        );
        @SuppressWarnings("unchecked")
        var raw = (Class<StorageObject>) loader.loadClass("live.MapperAccount");
        model = raw;
        @SuppressWarnings("unchecked")
        var codec = (StorageCodec<StorageObject, String>) loader.loadClass("live.MapperAccountStorageCodec")
            .getField("INSTANCE")
            .get(null);
        generated = codec;
        reflective = ReflectiveStorageCodecs.create(
            model,
            String.class,
            NamespacedKey.parse("test:mapper/" + RUN),
            1
        );
        try (var resource = MapperPersistenceIT.class.getResourceAsStream("/v3-mapper-extended.json")) {
            var snapshot = JsonLinesSource.read(
                resource,
                "actual-v3-mapper",
                Map.of("player-one", "account-1"),
                MigrationLimits.DEFAULT
            );
            legacy = MigrationPlan.build(
                snapshot,
                generated.schema(),
                new MigrationPlan.Mapping(
                    Map.of(),
                    Map.of("binary", LegacyValues::binaryBase64),
                    Map.of(),
                    false
                ),
                MigrationLimits.DEFAULT
            );
        }
    }

    @AfterAll
    static void release() throws Exception {
        if (loader != null) {
            loader.close();
        }
    }

    private static DataValue.ObjectValue richDocument() {
        var profile = DataValue.object(
            Map.of("name", DataValue.string("Alicia"), "level", DataValue.number(5))
        );
        var values = new LinkedHashMap<String, DataValue>();
        values.put("_id", DataValue.string("new"));
        values.put("alias", DataValue.string("SECOND-PLAYER"));
        values.put("sequence", DataValue.number(9007199254740997L));
        values.put("binary", DataValue.string("AAEC/w=="));
        values.put("counts", DataValue.object(Map.of("wins", DataValue.number(8))));
        values.put("tags", DataValue.array(List.of(DataValue.string("x"), DataValue.string("y"))));
        values.put("profile", profile);
        values.put("scores", DataValue.array(List.of(DataValue.number(7), DataValue.number(9))));
        values.put("history", DataValue.object(Map.of("3", DataValue.array(List.of(profile)))));
        values.put(
            "large",
            DataValue.number(new java.math.BigDecimal("123456789012345678901234567890"))
        );
        values.put(
            "notes",
            DataValue.array(
                Arrays.asList(
                    DataValue.string("multilingual ñ"),
                    DataValue.nil(),
                    DataValue.string("final")
                )
            )
        );
        values.put("optional", DataValue.nil());
        return DataValue.object(values);
    }

    private void exercise(Function<StorageSchema, DocumentStore> engine) throws Exception {
        var legacyDoc = legacy.entries().getFirst().data();
        var legacyCanonical = generated.encode(generated.decode(legacyDoc));
        var rich = richDocument();
        assertEquals(rich, reflective.encode(reflective.decode(rich)));
        // Actual insert-only safety path migrates the old BSON Extended JSON and physical alias.
        try (var runtime = StorageRuntime.virtual("mapper-migrate", TaskLimits.of(2, 8))) {
            var store = engine.apply(generated.schema());
            try (var repo = runtime.open(generated, store)) {
                assertTrue(new MigrationExecution(legacy, store).apply().complete());
                assertEquals(legacyDoc, store.find(StorageId.of("account-1")).orElseThrow().data());
                assertTrue(repo.insert(generated.decode(rich)).applied());
                assertEquals(rich, generated.encode(repo.find("new").orElseThrow().value()));
                assertEquals(2, repo.count(StoragePredicate.all()));
            }
        }
        // Reopen the same physical store with an independently built reflective schema.
        try (var runtime = StorageRuntime.virtual("mapper-reopen", TaskLimits.of(2, 8))) {
            var store = engine.apply(reflective.schema());
            try (var repo = runtime.open(reflective, store)) {
                var copy = repo.find("new").orElseThrow().value();
                assertEquals(rich, reflective.encode(copy));
                assertEquals(rich, generated.encode(copy));
                assertArrayEquals(
                    new byte[] { 0, 1, 2, -1 },
                    (byte[]) model.getMethod("binary").invoke(copy)
                );
                assertEquals(9007199254740997L, model.getMethod("sequence").invoke(copy));
                assertEquals(
                    new BigInteger("123456789012345678901234567890"),
                    model.getMethod("large").invoke(copy)
                );
                assertInstanceOf(ArrayList.class, model.getMethod("notes").invoke(copy));
                assertEquals(
                    legacyCanonical,
                    reflective.encode(repo.find("account-1").orElseThrow().value())
                );
                var old = repo.lookupUnique(
                    reflective.schema().field("alias"),
                    DataValue.string("PLAYER-ONE")
                )
                    .orElseThrow();
                assertEquals(StorageId.of("account-1"), old.id());
                var found = repo.lookupUnique(
                    reflective.schema().field("alias"),
                    DataValue.string("second-player")
                )
                    .orElseThrow();
                assertEquals(StorageId.of("new"), found.id());
                assertEquals(
                    1,
                    repo.count(
                        StoragePath.of("profile", "name").eq(DataValue.string("Alicia"))
                    )
                );
                assertEquals(2, repo.count(StoragePredicate.all()));
                assertTrue(repo.delete("new", found.revision()).applied());
                assertTrue(repo.delete("account-1", old.revision()).applied());
            }
        }
    }

    @TempDir
    Path files;

    @Test
    void yaml() throws Exception {
        exercise(schema -> YamlDocumentStore.open(files, schema));
    }

    @Test
    void sqlite() throws Exception {
        exercise(
            schema -> SqliteStorage.connect(
                "jdbc:sqlite:" + files.resolve("mapper.db"),
                null,
                null,
                schema,
                LIMITS,
                2,
                TIMEOUT
            )
        );
    }

    @Test
    void mongoStandalone() throws Exception {
        String uri = required("METEOR_TEST_MONGO_URI");
        exercise(
            schema -> MongoStorage.connect(
                uri,
                "meteor_mapper_" + RUN,
                schema,
                LIMITS,
                MongoStorage.Mode.STANDALONE
            )
        );
    }

    @Test
    void mongoReplica() throws Exception {
        String uri = required("METEOR_TEST_MONGO_REPLICA_URI");
        exercise(
            schema -> MongoStorage.connect(
                uri,
                "meteor_mapper_replica_" + RUN,
                schema,
                LIMITS,
                MongoStorage.Mode.TRANSACTIONAL
            )
        );
    }

    @Test
    void valkey() throws Exception {
        int port = Integer.parseInt(required("METEOR_TEST_VALKEY_PORT"));
        var config = new ValkeyClient.Config("127.0.0.1", port, null, null, 0, false, 4, TIMEOUT);
        exercise(schema -> ValkeyStorage.connect(config, "mapper-" + RUN, schema, LIMITS));
    }

    @Test
    void maria() throws Exception {
        String url = required("METEOR_TEST_MARIADB_URL");
        exercise(
            schema -> MariaDbStorage.connect(
                url,
                System.getenv("METEOR_TEST_MARIADB_USER"),
                System.getenv("METEOR_TEST_MARIADB_PASSWORD"),
                schema,
                LIMITS,
                2,
                TIMEOUT
            )
        );
    }

    @Test
    void mysql() throws Exception {
        String url = required("METEOR_TEST_MYSQL_URL");
        exercise(
            schema -> MySqlStorage.connect(
                url,
                System.getenv("METEOR_TEST_MYSQL_USER"),
                System.getenv("METEOR_TEST_MYSQL_PASSWORD"),
                schema,
                LIMITS,
                2,
                TIMEOUT
            )
        );
    }

    @Test
    void postgres() throws Exception {
        String url = required("METEOR_TEST_POSTGRESQL_URL");
        exercise(
            schema -> PostgreSqlStorage.connect(
                url,
                System.getenv("METEOR_TEST_POSTGRESQL_USER"),
                System.getenv("METEOR_TEST_POSTGRESQL_PASSWORD"),
                schema,
                LIMITS,
                2,
                TIMEOUT
            )
        );
    }

    private static String required(String name) {
        String value = System.getenv(name);
        assumeTrue(value != null, "Dedicated disposable fixture required: " + name);
        return value;
    }
}
