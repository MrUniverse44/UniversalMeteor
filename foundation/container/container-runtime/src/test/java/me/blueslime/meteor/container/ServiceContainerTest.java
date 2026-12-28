package me.blueslime.meteor.container;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.implementation.data.Implement;
import me.blueslime.meteor.implementation.data.Register;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ServiceContainerTest {
    @Test
    void isolationAndExactKeys() {
        try (var a = new ServiceContainer();
            var b = new ServiceContainer()) {
            a.register(CharSequence.class, "one");
            a.register(CharSequence.class, "named", "two");
            assertEquals("one", a.require(CharSequence.class));
            assertEquals("two", a.fetch(CharSequence.class, "named"));
            assertNull(a.fetch(String.class));
            assertNull(b.fetch(CharSequence.class));
            assertThrows(ServiceResolutionException.class, () -> b.require(CharSequence.class));
            assertThrows(
                IllegalStateException.class,
                () -> a.register(CharSequence.class, "duplicate")
            );
        }
    }

    @Test
    void ownerReplacementPersistenceAndStaleHandles() {
        try (var c = new ServiceContainer()) {
            String first = new String("owner"), second = new String("owner");
            var key = ServiceKey.of(String.class);
            var h = c.register(key, "first", RegistrationOptions.ownedBy(first));
            c.register(ServiceKey.of(Integer.class), 1, RegistrationOptions.ownedBy(first));
            c.register(ServiceKey.of(Long.class), 2L, RegistrationOptions.persistent(first));
            assertEquals(
                "first",
                c.replace(key, "second", RegistrationOptions.ownedBy(second)).orElseThrow()
            );
            h.close();
            assertEquals(1, c.unregisterOwner(first));
            assertEquals("second", c.require(String.class));
            assertEquals(2L, c.require(Long.class));
            assertEquals(1, c.unregisterOwner(second));
            assertNull(c.fetch(String.class));
            assertTrue(c.unregister(ServiceKey.of(Long.class)).isPresent());
        }
    }

    @Test
    void immutableGenerationAndClose() {
        var c = new ServiceContainer();
        c.register(String.class, "before");
        var snapshot = c.snapshot();
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        c.replace(ServiceKey.of(String.class), "after");
        assertEquals("before", snapshot.get(ServiceKey.of(String.class)).value());
        c.close();
        c.close();
        assertThrows(IllegalStateException.class, () -> c.fetch(String.class));
        assertThrows(IllegalStateException.class, () -> c.register(String.class, "closed"));
    }

    @Test
    void virtualThreadConcurrentCreationOnce() throws Exception {
        try (var c = new ServiceContainer();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var key = ServiceKey.of(Object.class);
            var count = new AtomicInteger();
            var start = new CountDownLatch(1);
            var tasks = new ArrayList<Future<Object>>();
            for (int i = 0; i < 128; i++) {
                tasks.add(
                    threads.submit(
                        () -> {
                            start.await();
                            return c.getOrCreate(
                                key,
                                resolver -> {
                                    count.incrementAndGet();
                                    return new Object();
                                }
                            );
                        }
                    )
                );
            }
            start.countDown();
            var first = tasks.getFirst().get(5, TimeUnit.SECONDS);
            for (var task : tasks) {
                assertSame(first, task.get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, count.get());
        }
    }

    @Test
    void cycleAndFailureCanRetry() {
        try (var c = new ServiceContainer()) {
            var key = ServiceKey.of(String.class);
            var integer = ServiceKey.of(Integer.class);
            assertThrows(
                ServiceResolutionException.class,
                () -> c.getOrCreate(
                    key,
                    r -> c.getOrCreate(
                        integer,
                        rr -> {
                            c.getOrCreate(key, rrr -> "never");
                            return 1;
                        }
                    )
                        .toString()
                )
            );
            assertTrue(c.snapshot().isEmpty());
            assertThrows(
                IllegalArgumentException.class,
                () -> c.getOrCreate(
                    key,
                    r -> {
                        throw new IllegalArgumentException("bad");
                    }
                )
            );
            assertEquals("ok", c.getOrCreate(key, r -> "ok"));
        }
    }

    @Test
    void batchValidatedBeforePublishing() {
        try (var c = new ServiceContainer()) {
            c.register(String.class, "original");
            var key = ServiceKey.of(String.class);
            assertThrows(
                IllegalArgumentException.class,
                () -> c.replaceAll(
                    List.of(
                        ServiceBinding.of(key, "new"),
                        ServiceBinding.of(key, "duplicate")
                    )
                )
            );
            assertEquals("original", c.require(String.class));
            c.replaceAll(
                List.of(
                    ServiceBinding.of(key, "new"),
                    ServiceBinding.of(ServiceKey.of(Integer.class), 2)
                )
            );
            var snapshot = c.snapshot();
            assertEquals("new", snapshot.get(key).value());
            assertEquals(2, snapshot.get(ServiceKey.of(Integer.class)).value());
        }
    }

    @Test
    void strictBatchNeverOverwritesAndStaleBatchCannotRemoveRepublishedBinding() {
        try (var c = new ServiceContainer()) {
            var key = ServiceKey.of(String.class, "one");
            var number = ServiceKey.of(Integer.class);
            var original = ServiceBinding.of(key, "original");
            var batch = c.registerAll(List.of(original, ServiceBinding.of(number, 3)));
            var before = c.snapshot();
            assertThrows(
                IllegalStateException.class,
                () -> c.registerAll(
                    List.of(
                        ServiceBinding.of(ServiceKey.of(Long.class), 9L),
                        original
                    )
                )
            );
            assertSame(before, c.snapshot());
            // Re-publishing the exact same record must still create a distinct publication.
            var published = c.snapshot().get(key);
            c.replaceAll(List.of(published));
            batch.close();
            batch.close();
            assertEquals("original", c.require(key));
            assertTrue(c.find(number).isEmpty());
            assertEquals(2, before.size());
        }
    }

    @Test
    void strictBatchClosureAndContainerCloseAreIdempotent() {
        var c = new ServiceContainer();
        var binding = ServiceBinding.of(ServiceKey.of(String.class), "value");
        var first = c.registerAll(List.of(binding));
        c.unregister(binding.key());
        var second = c.registerAll(List.of(binding));
        first.close();
        assertEquals("value", c.require(binding.key()));
        c.close();
        second.close();
        second.close();
    }

    static class Base {
        @Implement(identifier = "configured")
        private String injected;

        String inherited() {
            return injected;
        }

        @Register(identifier = "number")
        int number() {
            return 9;
        }
    }

    static class Derived extends Base {
        final CharSequence constructor;
        int method;

        @Implement
        Derived(CharSequence value) {
            constructor = value;
        }

        @Implement
        void apply(@Implement(identifier = "seed") int seed) {
            method = seed;
        }

        @Register(identifier = "derived")
        private String export() {
            return inherited() + constructor + method;
        }
    }

    @Test
    void deterministicInjectionAndExports() {
        try (var c = new ServiceContainer()) {
            c.register(String.class, "configured", "a");
            c.register(CharSequence.class, "b");
            c.register(int.class, "seed", 5);
            var value = c.create(Derived.class);
            assertEquals("a", value.inherited());
            assertEquals("ab5", c.require(String.class, "derived"));
            assertEquals(9, c.require(int.class, "number"));
            assertEquals(2, c.unregisterOwner(value));
        }
    }

    static class InvalidProvider {
        @Register
        String a() {
            return "never published";
        }

        @Register
        Integer z() {
            throw new IllegalStateException("provider failed");
        }
    }

    static class InvalidConstructor {
        @Implement
        InvalidConstructor() {
            throw new IllegalArgumentException("real cause");
        }
    }

    static class Ambiguous {
        Ambiguous(@Implement String s) {}

        Ambiguous(@Implement Integer i) {}
    }

    @Test
    void diagnosticsAndNoPartialExport() {
        try (var c = new ServiceContainer()) {
            var e = assertThrows(
                ServiceResolutionException.class,
                () -> c.create(InvalidProvider.class)
            );
            assertInstanceOf(IllegalStateException.class, e.getCause());
            assertTrue(c.snapshot().isEmpty());
            var constructor = assertThrows(
                ServiceResolutionException.class,
                () -> c.create(InvalidConstructor.class)
            );
            assertInstanceOf(IllegalArgumentException.class, constructor.getCause());
            assertTrue(
                assertThrows(ServiceResolutionException.class, () -> c.create(Ambiguous.class))
                    .getMessage()
                    .contains("Ambiguous")
            );
            assertThrows(ServiceResolutionException.class, () -> c.create(Runnable.class));
        }
    }
}
