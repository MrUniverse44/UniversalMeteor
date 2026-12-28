package me.blueslime.meteor.core.logging;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ProjectLoggerTest {
    @Test
    void linePrefixesAndScopesRetainThrowableWithoutGlobalMutation() {
        var entries = new ArrayList<LogEntry>();
        var sink = new LogSink() {
            public boolean isEnabled(LogLevel level) {
                return level != LogLevel.DEBUG;
            }

            public void write(LogEntry entry) {
                entries.add(entry);
            }
        };
        var owner = NamespacedKey.parse("app:plugin");
        var original = new ProjectLogger(new MeteorLogger(owner, sink));
        var module = original.module("storage")
            .withPrefixes(Map.of(LogLevel.INFO, "[INFO] ", LogLevel.ERROR, "[ERROR] "));
        module.debug((String) null); // disabled message is not inspected
        module.info("a\nb", "c");
        var error = new RuntimeException("test");
        module.error(error, "broken");
        original.info("parent");
        assertEquals(
            List.of(
                "[INFO] a",
                "[INFO] b",
                "[INFO] c",
                "[ERROR] broken",
                "[ERROR] " + error,
                "parent"
            ),
            entries.stream().map(LogEntry::message).toList()
        );
        assertEquals(owner.child("storage"), entries.getFirst().owner());
        assertSame(error, entries.get(4).cause());
        assertEquals(owner, entries.getLast().owner());
    }
}
