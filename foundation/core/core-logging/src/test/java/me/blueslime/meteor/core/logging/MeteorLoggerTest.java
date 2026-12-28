package me.blueslime.meteor.core.logging;

import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.slf4j.Logger;
import org.slf4j.spi.LoggingEventBuilder;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.logging.Handler;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class MeteorLoggerTest {
    static final NamespacedKey OWNER = NamespacedKey.parse("demo:runtime");

    static final class Capture implements LogSink {
        final Queue<LogEntry> entries = new ConcurrentLinkedQueue<>();

        @Override
        public boolean isEnabled(LogLevel level) {
            return level.ordinal() >= LogLevel.INFO.ordinal();
        }

        @Override
        public void write(LogEntry entry) {
            entries.add(entry);
        }
    }

    @Test
    void suppressesDisabledSupplierWithoutEvaluationAndEvaluatesEnabledOnce() {
        var sink = new Capture();
        var logger = new MeteorLogger(OWNER, sink);
        var calls = new AtomicInteger();
        logger.trace(
            () -> {
                throw new AssertionError("Disabled trace evaluated");
            }
        );
        logger.debug(
            () -> {
                throw new AssertionError("Disabled debug evaluated");
            }
        );
        logger.info(() -> "called-" + calls.incrementAndGet());
        assertEquals(1, calls.get());
        assertEquals("called-1", sink.entries.remove().message());
        assertTrue(sink.entries.isEmpty());
        assertFalse(new MeteorLogger(OWNER, LogSink.disabled()).isEnabled(LogLevel.ERROR));
    }

    @Test
    void childAndContextDoNotMutateParentOrSibling() {
        var sink = new Capture();
        var parent = new MeteorLogger(OWNER, sink).with("server", "survival");
        var child = parent.child("players").with("players", 42).with("ready", true);
        var sibling = parent.child("storage").with("server", "lobby");
        parent.info("parent");
        child.info("child");
        sibling.info("sibling");
        var first = sink.entries.remove();
        var second = sink.entries.remove();
        var third = sink.entries.remove();
        assertEquals(OWNER, first.owner());
        assertEquals(Map.of("server", "survival"), first.context().fields());
        assertEquals(OWNER.child("players"), second.owner());
        assertEquals(
            Map.of("server", "survival", "players", "42", "ready", "true"),
            second.context().fields()
        );
        assertEquals(Map.of("server", "lobby"), third.context().fields());
    }

    @Test
    void contextCopiesInputAndRejectsReservedInvalidOrNullFields() {
        var input = new LinkedHashMap<String, String>();
        input.put("alpha", "A");
        input.put("beta", "B");
        var context = new LogContext(input);
        input.clear();
        assertEquals(List.of("alpha", "beta"), List.copyOf(context.fields().keySet()));
        assertThrows(UnsupportedOperationException.class, () -> context.fields().put("other", "C"));
        assertThrows(
            IllegalArgumentException.class,
            () -> LogContext.of("meteor.owner", "spoofed")
        );
        assertThrows(IllegalArgumentException.class, () -> LogContext.of("bad key", "value"));
        assertThrows(NullPointerException.class, () -> LogContext.of("key", null));
        assertEquals("other", context.merge(LogContext.of("alpha", "other")).fields().get("alpha"));
        assertEquals("A", context.fields().get("alpha"));
    }

    @Test
    void exceptionsKeepIdentityCausesAndSuppressed() {
        var sink = new Capture();
        var logger = new MeteorLogger(OWNER, sink);
        var reason = new IOException("original");
        var error = new IllegalStateException("outer", reason);
        error.addSuppressed(new IOException("cleanup"));
        logger.error("Startup failed", error);
        var entry = sink.entries.remove();
        assertSame(error, entry.cause());
        assertSame(reason, entry.cause().getCause());
        assertEquals(1, entry.cause().getSuppressed().length);
        assertEquals(LogLevel.ERROR, entry.level());
    }

    @Test
    void explicitContextWorksAcrossVirtualThreadsWithoutCrossTalk() throws Exception {
        var sink = new Capture();
        var root = new MeteorLogger(OWNER, sink).with("network", "demo");
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 100; i++) {
                int id = i;
                tasks.add(executor.submit(() -> root.with("request", id).info("request-" + id)));
            }
            for (var task : tasks) {
                task.get(5, TimeUnit.SECONDS);
            }
        }
        assertEquals(100, sink.entries.size());
        for (var entry : sink.entries) {
            assertEquals("request-" + entry.context().fields().get("request"), entry.message());
            assertEquals("demo", entry.context().fields().get("network"));
        }
        assertFalse(root.context().fields().containsKey("request"));
    }

    @Test
    void julAdapterUsesNativeSeverityAndEscapesContextPreservingCause() {
        var records = new ArrayList<LogRecord>();
        var jul = java.util.logging.Logger.getAnonymousLogger();
        jul.setUseParentHandlers(false);
        jul.setLevel(java.util.logging.Level.ALL);
        var handler = new Handler() {
            @Override
            public void publish(LogRecord record) {
                records.add(record);
            }

            @Override
            public void flush() {}

            @Override
            public void close() {}
        };
        jul.addHandler(handler);
        var logger = MeteorLogger.jul(OWNER, jul).with("player", "a\nb\"c\\d\t");
        var cause = new IOException("cause");
        logger.trace("trace");
        logger.debug("debug");
        logger.info("info");
        logger.warn("warn");
        logger.error("error", cause);
        assertEquals(
            List.of(
                java.util.logging.Level.FINEST,
                java.util.logging.Level.FINE,
                java.util.logging.Level.INFO,
                java.util.logging.Level.WARNING,
                java.util.logging.Level.SEVERE
            ),
            records.stream().map(LogRecord::getLevel).toList()
        );
        assertEquals(
            "[demo:runtime] player=\"a\\nb\\\"c\\\\d\\t\" error",
            records.getLast().getMessage()
        );
        assertSame(cause, records.getLast().getThrown());
        jul.setLevel(java.util.logging.Level.WARNING);
        logger.info(
            () -> {
                throw new AssertionError("Disabled JUL supplier evaluated");
            }
        );
        assertEquals(5, records.size());
    }

    @Test
    void slf4jAdapterUsesNativeFluentKeyValuesAndCause() {
        var keys = new LinkedHashMap<String, Object>();
        var cause = new AtomicReference<Throwable>();
        var message = new AtomicReference<String>();
        var severity = new AtomicReference<org.slf4j.event.Level>();
        var builder = (LoggingEventBuilder) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] { LoggingEventBuilder.class },
            (proxy, method, args) -> {
                return switch (method.getName()) {
                case "addKeyValue" -> {
                    keys.put((String) args[0], args[1]);
                    yield proxy;
                }
                case "setCause" -> {
                    cause.set((Throwable) args[0]);
                    yield proxy;
                }
                case "log" -> {
                    message.set((String) args[0]);
                    yield null;
                }
                default -> throw new AssertionError(method);
                };
            }
        );
        var backend = (Logger) Proxy.newProxyInstance(
            getClass().getClassLoader(),
            new Class<?>[] { Logger.class },
            (proxy, method, args) -> switch (method.getName()) {
            case "isEnabledForLevel" ->
                args[0] == org.slf4j.event.Level.ERROR;
            case "atLevel" -> {
                severity.set((org.slf4j.event.Level) args[0]);
                yield builder;
            }
            default -> throw new AssertionError(method);
            }
        );
        var logger = MeteorLogger.slf4j(OWNER, backend)
            .with("extension", "pixelmotd")
            .with("generation", 4);
        var failure = new IOException("load failed");
        logger.debug(
            () -> {
                throw new AssertionError("Disabled SLF4J supplier evaluated");
            }
        );
        logger.error("Failure", failure);
        assertEquals(org.slf4j.event.Level.ERROR, severity.get());
        assertEquals(
            Map.of(
                "meteor.owner",
                OWNER.toString(),
                "extension",
                "pixelmotd",
                "generation",
                "4"
            ),
            keys
        );
        assertEquals("Failure", message.get());
        assertSame(failure, cause.get());
    }

    @Test
    void sinkExceptionsRemainVisibleAndNoFallbackIsSilentlyInstalled() {
        var problem = new IllegalStateException("sink failed");
        var logger = new MeteorLogger(
            OWNER,
            new LogSink() {
                public boolean isEnabled(LogLevel level) {
                    return true;
                }

                public void write(LogEntry entry) {
                    throw problem;
                }
            }
        );
        assertSame(problem, assertThrows(IllegalStateException.class, () -> logger.error("error")));
    }
}
