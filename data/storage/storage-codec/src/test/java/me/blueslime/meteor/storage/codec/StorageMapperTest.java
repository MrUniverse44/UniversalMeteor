package me.blueslime.meteor.storage.codec;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.storage.api.*;
import me.blueslime.meteor.storage.interfaces.*;
import org.junit.jupiter.api.Test;
import java.math.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

class StorageMapperTest {
    record Point(
        int x,
        @StorageKey(optional = true, defaultValue = "7") int y
    ) {}

    record GenericBox<T>(
        T content
    ) {}

    record Rich(
        @StorageIdentifier String id,
        byte[] binary,
        long sequence,
        BigInteger large,
        @StorageKey(indexElements = true) int[] scores,
        Point[] positions,
        Map<Integer, List<Point>> history,
        ArrayList<String> labels,
        LinkedHashSet<Long> ranks,
        ConcurrentHashMap<UUID, Point> accounts,
        CopyOnWriteArrayList<Integer> copies,
        @StorageKey(indexedPaths = { "content.x" }) GenericBox<Point> boxed,
        @StorageKey(optional = true) String note,
        @StorageIgnore String ignored
    )
        implements StorageObject{}

    @Test
    void scalarArraysCollectionsMapsGenericNestedAndNullPreserveTypes() {
        var mapper = StorageMapper.standard();
        var codec = mapper.entity(Rich.class, String.class, NamespacedKey.parse("test:rich"), 1);
        var uuid = UUID.fromString("7bbddde0-552d-4ef8-8f49-cf0eb848e31b");
        var account = new Rich(
            "a",
            new byte[] { 0, 1, 2, -1 },
            9007199254740993L,
            new BigInteger("123456789012345678901234567890"),
            new int[] { 1, 2, 3 },
            new Point[] { new Point(1, 2), null },
            Map.of(7, List.of(new Point(3, 4))),
            new ArrayList<>(Arrays.asList("x", null, "y")),
            new LinkedHashSet<>(List.of(7L, 8L)),
            new ConcurrentHashMap<>(Map.of(uuid, new Point(9, 10))),
            new CopyOnWriteArrayList<>(List.of(1, 2)),
            new GenericBox<>(new Point(3, 4)),
            null,
            "secret"
        );
        var doc = codec.encode(account);
        assertTrue(codec.schema().field("scores").arrayIndexed());
        assertEquals(
            List.of(new StoragePath(List.of("boxed", "content", "x"))),
            codec.schema().field("boxed").pathIndexes()
        );
        assertEquals(DataValue.string("AAEC/w=="), doc.get("binary").orElseThrow());
        assertEquals(DataValue.number(9007199254740993L), doc.get("sequence").orElseThrow());
        assertFalse(doc.values().containsKey("ignored"));
        var decoded = codec.decode(doc);
        assertArrayEquals(account.binary(), decoded.binary());
        assertNotSame(account.binary(), decoded.binary());
        assertArrayEquals(account.scores(), decoded.scores());
        assertArrayEquals(account.positions(), decoded.positions());
        assertEquals(account.large(), decoded.large());
        assertEquals(account.history(), decoded.history());
        assertEquals(account.labels(), decoded.labels());
        assertInstanceOf(ArrayList.class, decoded.labels());
        decoded.labels().add("mutable concrete");
        assertInstanceOf(LinkedHashSet.class, decoded.ranks());
        assertInstanceOf(CopyOnWriteArrayList.class, decoded.copies());
        assertEquals(account.accounts(), decoded.accounts());
        assertEquals(account.boxed(), decoded.boxed());
        assertNull(decoded.note());
        assertNull(decoded.ignored());
        assertEquals(doc, codec.encode(codec.decode(doc)));
        assertThrows(
            StorageException.class,
            () -> codec.decode(doc.with("sequence", DataValue.string("1")))
        );
        assertThrows(
            StorageException.class,
            () -> codec.decode(doc.with("binary", DataValue.string("!!!")))
        );
    }

    static class Base<T> {
        @StorageKey(key = "old")
        T value;
    }

    static final class Inherited extends Base<Point> {
        final String name;

        @StorageConstructor
        Inherited(@StorageKey(key = "name", defaultValue = "fallback") String input) {
            name = input;
        }
    }

    @Test
    void genericInheritanceAndConstructorParameterDefaultPreserveMapping() {
        var mapper = StorageMapper.standard();
        var original = new Inherited("one");
        original.value = new Point(5, 6);
        var round = mapper.decode(mapper.encode(original, Inherited.class), Inherited.class);
        assertEquals("one", round.name);
        assertEquals(original.value, round.value);
        var missing = DataValue.object(Map.of("old", DataValue.object(Map.of("x", DataValue.number(2)))));
        var decoded = mapper.decode(missing, Inherited.class);
        assertEquals("fallback", decoded.name);
        assertEquals(new Point(2, 7), decoded.value);
    }

    static final class Node {
        String label;

        @StorageKey(optional = true)
        Node next;

        Node() {}

        Node(String label, Node next) {
            this.label = label;
            this.next = next;
        }
    }

    @Test
    void recursiveSchemasCanRepresentTreesButCyclesAndExcessDepthFail() {
        var mapper = StorageMapper.standard();
        var codec = mapper.codec(Node.class);
        assertSame(codec, mapper.codec(Node.class));
        var first = new Node("a", new Node("b", null));
        var restored = codec.decode(codec.encode(first));
        assertEquals("b", restored.next.label);
        first.next.next = first;
        assertThrows(SerializationException.class, () -> codec.encode(first));
        first.next.next = null;
        assertEquals("b", codec.decode(codec.encode(first)).next.label);
        var small = StorageMapper.builder().limits(new SerializationLimits(1000, 4, 16, 128)).build();
        assertThrows(
            SerializationException.class,
            () -> small.encode(
                new Node(
                    "a",
                    new Node(
                        "b",
                        new Node("c", new Node("d", new Node("e", null)))
                    )
                ),
                Node.class
            )
        );
        List<Object> cycle = new ArrayList<>();
        cycle.add(cycle);
        var type = new StorageTypeRef<List<Object>>() {};
        assertThrows(SerializationException.class, () -> mapper.encode(cycle, type));
        assertThrows(StorageException.class, () -> mapper.codec(Thread.class));
    }

    record Token(
        String value
    ) {}

    static final class TokenCodec implements Codec<Token> {
        public DataValue encode(Token value) {
            return DataValue.string("token:" + value.value());
        }

        public Token decode(DataValue data) {
            String value = Codecs.STRING.decode(data);
            if (!value.startsWith("token:")) {
                throw new SerializationException("bad token");
            }
            return new Token(value.substring(6));
        }
    }

    static final class CustomList<E> extends ArrayList<E> {}

    record Adapted(
        @StorageIdentifier String id,
        @StorageAdapter(TokenCodec.class) Token token
    )
        implements StorageObject {}

    record WithDefaults(
        @StorageKey(defaultValue = "x") Token token,
        CustomList<Integer> numbers
    ) {}

    @Test
    void explicitAdaptersDefaultConvertersAndCollectionFactoriesAreScoped() {
        var mapper = StorageMapper.builder()
            .codec(Token.class, new TokenCodec())
            .defaultConverter(Token.class, Token::new)
            .collectionFactory(CustomList.class, CustomList::new)
            .build();
        var mapped = mapper.decode(
            DataValue.object(
                Map.of("numbers", DataValue.array(List.of(DataValue.number(5))))
            ),
            WithDefaults.class
        );
        assertEquals(new Token("x"), mapped.token());
        assertInstanceOf(CustomList.class, mapped.numbers());
        assertEquals(new Token("a"), mapper.convertDefault(Token.class, "a"));
        assertEquals(
            DataValue.string("token:x"),
            ((DataValue.ObjectValue) mapper.encode(mapped, WithDefaults.class))
                .get("token")
                .orElseThrow()
        );
        var defaultMapper = StorageMapper.standard();
        assertThrows(
            StorageException.class,
            () -> defaultMapper.codec(new StorageTypeRef<CustomList<Integer>>() {})
        );
        var entity = defaultMapper.entity(
            Adapted.class,
            String.class,
            NamespacedKey.parse("test:adapt"),
            1
        );
        var adapted = new Adapted("a", new Token("v"));
        assertEquals(adapted, entity.decode(entity.encode(adapted)));
    }

    enum Status {
        READY;

        @Override
        public String toString() {
            return "ready-legacy";
        }
    }

    record Legacy(
        @StorageKey(defaultValue = "42") long amount,
        @StorageKey(defaultValue = "ready-legacy") Status status,
        @StorageKey(optional = true) String nullable
    ) {}

    static final class LegacyMutable {
        String initialized = "preserve";
        int count = 7;
    }

    @Test
    void explicitLegacyInputDefaultsCoercionEnumAndInitializers() {
        var mapper = StorageMapper.builder().legacyInput().build();
        var value = mapper.decode(
            DataValue.object(
                Map.of(
                    "amount",
                    DataValue.string("9007199254740993"),
                    "status",
                    DataValue.nil()
                )
            ),
            Legacy.class
        );
        assertEquals(9007199254740993L, value.amount());
        assertEquals(Status.READY, value.status());
        assertNull(value.nullable());
        assertEquals(
            Status.READY,
            mapper.codec(Status.class).decode(DataValue.string("ready-legacy"))
        );
        assertEquals(DataValue.string("READY"), mapper.codec(Status.class).encode(Status.READY));
        assertEquals(
            "preserve",
            mapper.decode(DataValue.object(), LegacyMutable.class).initialized
        );
        assertEquals(7, mapper.decode(DataValue.object(), LegacyMutable.class).count);
        assertThrows(
            SerializationException.class,
            () -> StorageMapper.standard()
                .codec(Status.class)
                .decode(DataValue.string("ready-legacy"))
        );
        assertThrows(
            ArithmeticException.class,
            () -> StorageCodecs.BIG_INTEGER.decode(DataValue.number(new BigDecimal("1.1")))
        );
        assertThrows(
            SerializationException.class,
            () -> StorageCodecs.DOUBLE.decode(DataValue.number(new BigDecimal("1e-9999")))
        );
    }

    @Test
    void actualJsonFormatsAndLegacyRootWrappers() {
        var mapper = StorageMapper.standard();
        var json = new me.blueslime.meteor.serialization.json.JsonFormat();
        var type = new StorageTypeRef<List<Point>>() {};
        var points = List.of(new Point(1, 2), new Point(3, 4));
        assertEquals(points, mapper.read(mapper.write(points, type, json), type, json));
        assertEquals(DataValue.nil(), mapper.encodeNullable(null, String.class));
        assertNull(mapper.decodeNullable(DataValue.nil(), String.class));
        var legacy = StorageMapper.builder().legacyInput().build();
        assertEquals(9L, legacy.readLegacyEnvelope("{\"v\":9}", Long.class, json));
        assertEquals(
            points,
            legacy.readLegacyEnvelope(
                "{\"list\":[{\"x\":1,\"y\":2},{\"x\":3,\"y\":4}]}",
                type,
                json
            )
        );
        var raw = legacy.readLegacyEnvelope("{\"list\":[1,\"text\",null]}", List.class, json);
        assertEquals(Arrays.asList(BigDecimal.ONE, "text", null), raw);
        assertThrows(
            SerializationException.class,
            () -> legacy.readLegacyEnvelope("{\"v\":9,\"other\":2}", Long.class, json)
        );
    }

    @Test
    void neutralMapperAndJsonNeedNoMongoOrBsonDriver() {
        var mapper = StorageMapper.standard();
        var json = new me.blueslime.meteor.serialization.json.JsonFormat();
        assertEquals(
            "legacy",
            mapper.read(mapper.write("legacy", String.class, json), String.class, json)
        );
        assertThrows(
            ClassNotFoundException.class,
            () -> Class.forName(
                "org.bson.Document",
                false,
                StorageMapper.class.getClassLoader()
            )
        );
        assertThrows(
            ClassNotFoundException.class,
            () -> Class.forName(
                "com.mongodb.client.MongoClient",
                false,
                StorageMapper.class.getClassLoader()
            )
        );
    }

    @Test
    void storageConstructorValuesAreDecodedOnlyOncePerObject() {
        var calls = new AtomicInteger();
        var field = StorageField.required(
            "v",
            Codec.of(
                DataValue::string,
                v -> {
                    calls.incrementAndGet();
                    return Codecs.STRING.decode(v);
                }
            )
        );
        var id = StorageField.id(Codecs.STRING);
        record Counted(
            String id,
            String v
        ) {}
        var codec = StorageCodecs.builder(
            Counted.class,
            NamespacedKey.parse("test:decode"),
            1,
            id,
            Counted::id,
            v -> {
                assertEquals(v.get(field), v.get(field));
                return new Counted(v.get(id), v.get(field));
            }
        )
            .field(field, Counted::v)
            .build();
        var doc = codec.encode(new Counted("a", "x"));
        assertEquals(0, calls.get());
        assertEquals(new Counted("a", "x"), codec.decode(doc));
        assertEquals(1, calls.get());
        codec.schema().validate(doc);
        assertEquals(2, calls.get());
    }
}
