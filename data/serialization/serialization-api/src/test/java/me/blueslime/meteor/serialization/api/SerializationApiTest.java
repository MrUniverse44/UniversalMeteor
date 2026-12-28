package me.blueslime.meteor.serialization.api;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class SerializationApiTest {
    @Test
    void immutableTreeDistinguishesAbsentAndNull() {
        var backing = new LinkedHashMap<String, DataValue>();
        backing.put("present", DataValue.nil());
        var array = new ArrayList<DataValue>(List.of(DataValue.bool(true)));
        backing.put("array", DataValue.array(array));
        var value = DataValue.object(backing);
        backing.clear();
        array.clear();
        assertEquals(DataValue.nil(), value.get("present").orElseThrow());
        assertTrue(value.get("absent").isEmpty());
        assertEquals(
            List.of(DataValue.bool(true)),
            ((DataValue.ArrayValue) value.get("array").orElseThrow()).values()
        );
        assertThrows(UnsupportedOperationException.class, () -> value.values().clear());
        assertThrows(
            UnsupportedOperationException.class,
            () -> ((DataValue.ArrayValue) value.values().get("array")).values().clear()
        );
        assertEquals(2, value.values().size());
        assertEquals(3, value.with("added", DataValue.number(1)).values().size());
        assertThrows(
            NullPointerException.class,
            () -> DataValue.object(Collections.singletonMap("x", null))
        );
    }

    @Test
    void exactNumbersAndStrictCodecs() {
        assertEquals(DataValue.number(new BigDecimal("1.000")), DataValue.number(1));
        assertEquals(Long.MAX_VALUE, Codecs.LONG.decode(DataValue.number(Long.MAX_VALUE)));
        assertThrows(
            SerializationException.class,
            () -> Codecs.INT.decode(DataValue.number(Long.MAX_VALUE))
        );
        assertThrows(
            SerializationException.class,
            () -> Codecs.LONG.decode(DataValue.number(new BigDecimal("1.50")))
        );
        assertThrows(SerializationException.class, () -> Codecs.INT.decode(DataValue.string("12")));
        assertThrows(
            SerializationException.class,
            () -> Codecs.BOOLEAN.decode(DataValue.number(1))
        );
    }

    @Test
    void immutableCollectionsAndCustomRecordCodec() {
        record Point(
            int x,
            int y
        ) {}
        Codec<Point> point = Codec.of(
            p -> DataValue.object(
                Map.of(
                    "x",
                    Codecs.INT.encode(p.x()),
                    "y",
                    Codecs.INT.encode(p.y())
                )
            ),
            v -> {
                var o = Codecs.OBJECT.decode(v);
                return new Point(
                    Codecs.INT.decode(o.get("x").orElseThrow()),
                    Codecs.INT.decode(o.get("y").orElseThrow())
                );
            }
        );
        var codec = Codecs.map(Codecs.list(point));
        var input = Map.of("p", List.of(new Point(1, 2), new Point(-5, 7)));
        var decoded = codec.decode(codec.encode(input));
        assertEquals(input, decoded);
        assertThrows(UnsupportedOperationException.class, decoded::clear);
        assertThrows(UnsupportedOperationException.class, () -> decoded.get("p").clear());
        var uuid = java.util.UUID.randomUUID();
        assertEquals(uuid, Codecs.UUID.decode(Codecs.UUID.encode(uuid)));
        assertThrows(
            SerializationException.class,
            () -> Codecs.UUID.decode(DataValue.string("1-1-1-1-1"))
        );
    }

    @Test
    void optionalExplicitNullAndEnum() {
        var optional = Codecs.optional(Codecs.STRING);
        assertEquals(DataValue.nil(), optional.encode(Optional.empty()));
        assertEquals(Optional.empty(), optional.decode(DataValue.nil()));
        assertEquals(Optional.of("a"), optional.decode(DataValue.string("a")));
        assertThrows(SerializationException.class, () -> Codecs.STRING.decode(DataValue.nil()));
        var codec = Codecs.enumeration(Thread.State.class);
        assertEquals(Thread.State.RUNNABLE, codec.decode(codec.encode(Thread.State.RUNNABLE)));
        assertThrows(
            SerializationException.class,
            () -> codec.decode(DataValue.string("runnable"))
        );
    }

    @Test
    void rejectMalformedUnicodeAndBoundTree() {
        assertEquals("🚀", DataValue.string("🚀").value());
        assertThrows(SerializationException.class, () -> DataValue.string("\uD800"));
        assertThrows(
            SerializationException.class,
            () -> DataValue.object(Map.of("\uDC00", DataValue.nil()))
        );
        var limits = new SerializationLimits(40, 2, 3, 8);
        var child = DataValue.string("a");
        limits.validate(DataValue.array(List.of(child, child)));
        assertThrows(
            SerializationException.class,
            () -> limits.validate(DataValue.array(List.of(child, child, child)))
        );
        assertThrows(
            SerializationException.class,
            () -> limits.validate(DataValue.array(List.of(DataValue.array(List.of(child)))))
        );
        assertThrows(
            SerializationException.class,
            () -> limits.validate(DataValue.string("123456789"))
        );
    }
}
