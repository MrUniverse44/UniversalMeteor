package me.blueslime.meteor.configuration.yaml;

import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.serialization.json.JsonFormat;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.Executors;
import static org.junit.jupiter.api.Assertions.*;

class YamlFormatTest {
    private final YamlFormat yaml = new YamlFormat();

    @Test
    void plainLegacyStyleYamlWithExplicitScalarContract() {
        var doc = yaml.decodeObject(
            """
                # PixelMOTD-like source
                server:
                  name: SuiteMC
                  online: true
                  max-players: 100
                  mode: on
                  date: 2026-12-25
                motds:
                  - "&aWelcome!"
                  - 'A line: with a colon'
                hexadecimal: 0x10
                octal: 0o10
                decimal: 0.1234567890123456789012
                missing:
                quoted: "true"
                """
        );
        var server = Codecs.OBJECT.decode(doc.get("server").orElseThrow());
        assertEquals(DataValue.bool(true), server.get("online").orElseThrow());
        assertEquals(DataValue.string("on"), server.get("mode").orElseThrow());
        assertEquals(DataValue.string("2026-12-25"), server.get("date").orElseThrow());
        assertEquals(DataValue.number(16), doc.get("hexadecimal").orElseThrow());
        assertEquals(DataValue.number(8), doc.get("octal").orElseThrow());
        assertEquals(
            DataValue.number(new BigDecimal("0.1234567890123456789012")),
            doc.get("decimal").orElseThrow()
        );
        assertEquals(DataValue.nil(), doc.get("missing").orElseThrow());
        assertEquals(DataValue.string("true"), doc.get("quoted").orElseThrow());
        assertEquals(doc, yaml.decode(yaml.encode(doc)));
        assertEquals(DataValue.object(), yaml.decodeObject("# only a comment\n"));
    }

    @Test
    void crossFormatRoundTripPreservesExactTree() {
        var json = new JsonFormat();
        var data = json.decodeObject(
            """
                {"123":"numeric key","<<":"literal merge key","on":"yes","n":null,"bool":true,
                "data":[{},[],0,1e100,-1e-100,"🚀","line\\nline","\\u0000"]}
                """
        );
        var rendered = yaml.encode(data);
        assertEquals(data, yaml.decode(rendered), rendered);
        assertEquals(data, json.decode(json.encode(yaml.decode(rendered))));
    }

    @Test
    void hostileOrUnsupportedYamlIsRejectedRatherThanConstructed() {
        for (String invalid : List.of(
            "x: 1\nx: 2",
            "a: &x value\nb: *x",
            "x: &x [*x]",
            "a: &x {k: 1}\nb: *x",
            "x: !!java.net.URL ['http://example.invalid']",
            "x: !custom v",
            "1: numeric",
            "x: .nan",
            "x: .inf",
            "x: !!bool yes",
            "x: !!int nonsense",
            "x: !!timestamp 2026-12-25",
            "x: {<<: {a: 1}}",
            "---\nx: 1\n---\ny: 2",
            "x: [",
            "a: &only 1"
        )) {
            assertThrows(SerializationException.class, () -> yaml.decode(invalid), invalid);
        }
        assertThrows(SerializationException.class, () -> yaml.decodeObject("[1,2]"));
    }

    @Test
    void inputOutputBoundsAndThreadSafety() throws Exception {
        var tiny = new YamlFormat(new SerializationLimits(30, 2, 3, 8));
        assertThrows(SerializationException.class, () -> tiny.decode("a: {b: 2}"));
        assertThrows(SerializationException.class, () -> tiny.decode("[1,2,3]"));
        assertThrows(SerializationException.class, () -> tiny.decode("a: 123456789"));
        assertThrows(
            SerializationException.class,
            () -> tiny.encode(DataValue.string("123456789"))
        );
        var small = new YamlFormat(new SerializationLimits(10, 2, 10, 10));
        assertThrows(
            SerializationException.class,
            () -> small.encode(DataValue.string("\n\n\n\n\n"))
        );
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 50; i++) {
                final int n = i;
                tasks.add(
                    executor.submit(
                        () -> {
                            var tree = DataValue.object(Map.of("n", DataValue.number(n)));
                            return tree.equals(yaml.decode(yaml.encode(tree)));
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
