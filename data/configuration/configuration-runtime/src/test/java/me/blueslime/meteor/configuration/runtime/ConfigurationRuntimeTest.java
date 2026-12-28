package me.blueslime.meteor.configuration.runtime;

import me.blueslime.meteor.configuration.api.*;
import me.blueslime.meteor.serialization.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;
import org.junit.jupiter.api.Test;
import java.io.IOException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static me.blueslime.meteor.configuration.api.ReloadResult.Status.*;

class ConfigurationRuntimeTest {
    static final NamespacedKey ID = NamespacedKey.parse("test:config");
    static final ConfigKey<Integer> MIN = ConfigKey.defaulted("min", Codecs.INT, 1);
    static final ConfigKey<Integer> MAX = ConfigKey.defaulted("max", Codecs.INT, 10);
    static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-25T12:00:00Z"), ZoneOffset.UTC);

    record Range(
        int min,
        int max
    ) {}

    static final ConfigurationDefinition<Range> DEFINITION = new ConfigurationDefinition<>(
        ConfigurationSchema.of(MIN, MAX),
        values -> {
            int min = values.get(MIN), max = values.get(MAX);
            if (min > max) {
                throw new ConfigurationValidationException(
                    MAX.path(),
                    "max must be >= min"
                );
            }
            return new Range(min, max);
        }
    );

    static final class MemorySource implements ConfigurationSource {
        volatile DataValue.ObjectValue data;
        volatile boolean failWrite;

        @Override
        public Optional<DataValue.ObjectValue> read() {
            return Optional.ofNullable(data);
        }

        @Override
        public synchronized boolean create(DataValue.ObjectValue document) throws IOException {
            if (data != null) {
                return false;
            }
            replace(document);
            return true;
        }

        @Override
        public void replace(DataValue.ObjectValue document) throws IOException {
            if (failWrite) {
                throw new IOException("simulated failure");
            }
            data = document;
        }
    }

    static DataValue.ObjectValue input(int min, int max) {
        return DataValue.object(Map.of("min", DataValue.number(min), "max", DataValue.number(max)));
    }

    @Test
    void initializeDefaultsReloadAndRejectMissingAfterActivation() {
        var source = new MemorySource();
        try (var config = new ConfigurationHandle<>(ID, source, DEFINITION, CLOCK, null)) {
            assertTrue(config.current().isEmpty());
            assertEquals(REJECTED, config.reload().status());
            assertEquals(APPLIED, config.initialize().status());
            assertEquals(input(1, 10), source.data);
            var original = config.snapshot();
            assertEquals(CLOCK.instant(), original.loadedAt());
            assertEquals(1, original.revision());
            assertEquals(UNCHANGED, config.reload().status());
            assertSame(original, config.snapshot());
            source.data = input(2, 11);
            assertEquals(APPLIED, config.reload().status());
            assertEquals(new Range(2, 11), config.snapshot().value());
            var lastGood = config.snapshot();
            source.data = input(9, 3);
            var result = config.reload();
            assertEquals(REJECTED, result.status());
            assertEquals("max", result.issues().getFirst().path());
            assertSame(lastGood, config.snapshot());
            source.data = null;
            assertEquals(REJECTED, config.initialize().status());
            assertNull(source.data);
            assertSame(lastGood, config.snapshot());
        }
    }

    @Test
    void invalidCandidateOrFailedSaveRetainsDiskAndActiveRevision() {
        var source = new MemorySource();
        try (var config = new ConfigurationHandle<>(ID, source, DEFINITION)) {
            assertEquals(APPLIED, config.initialize().status());
            var snapshot = config.snapshot();
            assertEquals(REJECTED, config.replace(input(30, 10)).status());
            assertSame(snapshot, config.snapshot());
            assertEquals(input(1, 10), source.data);
            source.failWrite = true;
            assertEquals(REJECTED, config.replace(input(2, 10)).status());
            assertSame(snapshot, config.snapshot());
            assertEquals(input(1, 10), source.data);
            source.failWrite = false;
            assertEquals(APPLIED, config.replace(input(3, 15)).status());
            assertEquals(input(3, 15), source.data);
            assertEquals(2, config.snapshot().revision());
        }
    }

    @Test
    void initializationRaceUsesWinnerAndNeverOverwritesIt() {
        var winner = input(7, 8);
        var source = new ConfigurationSource() {
            DataValue.ObjectValue data;

            @Override
            public Optional<DataValue.ObjectValue> read() {
                return Optional.ofNullable(data);
            }

            @Override
            public boolean create(DataValue.ObjectValue document) {
                data = winner;
                return false;
            }

            @Override
            public void replace(DataValue.ObjectValue document) {
                fail("Must not overwrite winner");
            }
        };
        try (var config = new ConfigurationHandle<>(ID, source, DEFINITION)) {
            assertEquals(APPLIED, config.initialize().status());
            assertEquals(new Range(7, 8), config.snapshot().value());
        }
    }

    @Test
    void firstInitializationWithMissingRequiredKeyDoesNotCreate() {
        var source = new MemorySource();
        var key = ConfigKey.required("secret", Codecs.STRING);
        try (var config = new ConfigurationHandle<>(
            ID,
            source,
            ConfigurationDefinition.values(ConfigurationSchema.of(key))
        )) {
            assertEquals(REJECTED, config.initialize().status());
            assertTrue(config.current().isEmpty());
            assertNull(source.data);
        }
    }

    @Test
    void slowCompilationKeepsOldSnapshotAndConcurrentReadersCoherent() throws Exception {
        var source = new MemorySource();
        var entered = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var definition = new ConfigurationDefinition<>(
            DEFINITION.schema(),
            values -> {
                if (calls.incrementAndGet() > 1) {
                    entered.countDown();
                    try {
                        if (!proceed.await(5, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("timeout");
                        }
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(ex);
                    }
                }
                return DEFINITION.compile(values);
            }
        );
        try (var config = new ConfigurationHandle<>(ID, source, definition);
            var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            config.initialize();
            var original = config.snapshot();
            source.data = input(20, 30);
            var reload = executor.submit(config::reload);
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var readers = new ArrayList<Future<Boolean>>();
                for (int i = 0; i < 100; i++) {
                    readers.add(
                        executor.submit(
                            () -> {
                                var snapshot = config.snapshot();
                                return snapshot == original
                                    && snapshot.get(MIN) == snapshot.value().min()
                                    && snapshot.get(MAX) == snapshot.value().max();
                            }
                        )
                    );
                }
                for (var reader : readers) {
                    assertTrue(reader.get(5, TimeUnit.SECONDS));
                }
            } finally {
                proceed.countDown();
            }
            assertEquals(APPLIED, reload.get(5, TimeUnit.SECONDS).status());
            assertEquals(new Range(20, 30), config.snapshot().value());
            assertEquals(2, config.snapshot().revision());
            assertEquals(UNCHANGED, config.reload().status());
            assertEquals(2, calls.get()); // unchanged inputs do not recompile
        }
    }

    @Test
    void eventOnlyAfterPublicationAndListenerFailureCannotRollBack() {
        var source = new MemorySource();
        try (var bus = new EventBus();
            var config = new ConfigurationHandle<>(ID, source, DEFINITION, CLOCK, bus)) {
            var revisions = new ArrayList<Long>();
            bus.subscribe(
                ConfigurationChanged.class,
                ID,
                event -> {
                    assertEquals(event.revision(), config.snapshot().revision());
                    assertEquals(event.id(), ID);
                    revisions.add(event.revision());
                }
            );
            bus.subscribe(
                ConfigurationChanged.class,
                ID,
                event -> {
                    throw new IllegalStateException("listener failed");
                }
            );
            var result = config.initialize();
            assertEquals(APPLIED, result.status());
            assertFalse(result.issues().isEmpty());
            assertEquals(UNCHANGED, config.reload().status());
            source.data = input(20, 10);
            assertEquals(REJECTED, config.reload().status());
            assertEquals(List.of(1L), revisions);
            assertEquals(1, config.snapshot().revision());
            config.close();
            assertFalse(bus.isClosed());
            assertTrue(config.current().isEmpty());
            assertThrows(IllegalStateException.class, config::reload);
        }
    }

    @Test
    void scopedAsyncReloadAndCancellationBeforeCommit() throws Exception {
        var source = new MemorySource();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var definition = new ConfigurationDefinition<>(
            DEFINITION.schema(),
            values -> {
                if (values.get(MIN) == 8) {
                    entered.countDown();
                    // Deliberately cooperate only at the runtime's commit checkpoint.
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                return DEFINITION.compile(values);
            }
        );
        try (var executor = TaskExecutor.io("config-test", TaskLimits.of(2, 8));
            var scope = executor.openScope(ID);
            var config = new ConfigurationHandle<>(ID, source, definition)) {
            config.initialize();
            source.data = input(2, 12);
            assertEquals(
                APPLIED,
                config.reloadAsync(scope).await(Duration.ofSeconds(5)).orThrow().status()
            );
            var before = config.snapshot();
            source.data = input(8, 12);
            var reload = config.reloadAsync(scope);
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                assertTrue(reload.cancel());
            } finally {
                release.countDown();
            }
            assertInstanceOf(TaskResult.Cancelled.class, reload.await(Duration.ofSeconds(5)));
            assertSame(before, config.snapshot());
            assertTrue(scope.awaitIdle(Duration.ofSeconds(5)));
        }
    }
}
