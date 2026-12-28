package me.blueslime.meteor.serialization.json;

import me.blueslime.meteor.serialization.api.*;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class JsonFormatTest {
    private final JsonFormat json = new JsonFormat();

    @Test
    void roundTripExactValuesAndShape() {
        String text = """
            {"strings":["", "🚀", "one\\ntwo", "true"],"big":9223372036854775808123456789,
             "decimal":0.00000000000000123,"false":false,"null":null,"empty":{}}
            """;
        var tree = json.decodeObject(text);
        assertEquals(
            new BigDecimal("9223372036854775808123456789"),
            Codecs.DECIMAL.decode(tree.get("big").orElseThrow())
        );
        assertEquals(tree, json.decode(json.encode(tree)));
        assertEquals(
            tree,
            json.decode(new JsonFormat(SerializationLimits.DEFAULT, true).encode(tree))
        );
        assertTrue(json.encode(tree).contains("\"null\":null"));
        assertEquals("100", json.encode(DataValue.number(100)));
    }

    @Test
    void rejectInvalidAndDuplicateKeysIncludingEscapedEquivalent() {
        for (String text : List.of(
            "",
            "{a:1}",
            "{\"a\":1,\"a\":2}",
            "{\"a\":1,\"\\u0061\":2}",
            "[1,]",
            "true false",
            "NaN",
            "01",
            "/*comment*/{}",
            "{\"a\":1e99999999999}",
            "\"\\ud800\""
        )) {
            assertThrows(SerializationException.class, () -> json.decode(text), text);
        }
        assertThrows(SerializationException.class, () -> json.decodeObject("[]"));
    }

    @Test
    void strictLimitsApplyToReadAndWrite() {
        var tiny = new JsonFormat(new SerializationLimits(30, 2, 3, 8), false);
        assertEquals(
            DataValue.array(List.of(DataValue.number(1), DataValue.number(2))),
            tiny.decode("[1,2]")
        );
        assertThrows(SerializationException.class, () -> tiny.decode("[[1]]"));
        assertThrows(SerializationException.class, () -> tiny.decode("[1,2,3]"));
        assertThrows(SerializationException.class, () -> tiny.decode("\"123456789\""));
        assertThrows(
            SerializationException.class,
            () -> tiny.encode(DataValue.string("123456789"))
        );
        var escaped = new JsonFormat(new SerializationLimits(10, 2, 10, 10), false);
        assertThrows(
            SerializationException.class,
            () -> escaped.encode(DataValue.string("\n\n\n\n\n"))
        );
    }

    @Test
    void reusableAcrossVirtualThreads() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 100; i++) {
                final int number = i;
                tasks.add(
                    executor.submit(
                        () -> {
                            var value = DataValue.object(Map.of("i", DataValue.number(number)));
                            return json.decode(json.encode(value)).equals(value);
                        }
                    )
                );
            }
            for (var task : tasks) {
                assertTrue(task.get());
            }
        }
    }
}
