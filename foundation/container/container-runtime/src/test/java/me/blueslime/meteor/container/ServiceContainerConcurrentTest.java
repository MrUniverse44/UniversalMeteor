package me.blueslime.meteor.container;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.*;

import static org.junit.jupiter.api.Assertions.*;

class ServiceContainerConcurrentTest {
    @Test
    void independentFactoriesAndRegistryMutationAreNotSerializedBehindAFactory() throws Exception {
        try (var registry = new ServiceContainer();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var first = threads.submit(
                () -> registry.getOrCreate(
                    ServiceKey.of(String.class),
                    r -> {
                        entered.countDown();
                        await(release);
                        return "first";
                    }
                )
            );
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertEquals(
                    4,
                    threads.submit(
                        () -> registry.getOrCreate(
                            ServiceKey.of(Integer.class),
                            r -> 4
                        )
                    )
                        .get(3, TimeUnit.SECONDS)
                );
                assertThrows(
                    IllegalStateException.class,
                    () -> registry.register(String.class, "conflict")
                );
                registry.register(Long.class, 9L);
                assertEquals(9L, registry.require(Long.class));
            } finally {
                release.countDown();
            }
            assertEquals("first", first.get(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void crossThreadConstructionCycleFailsAndKeysCanRetry() throws Exception {
        try (var registry = new ServiceContainer();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = ServiceKey.of(String.class);
            var b = ServiceKey.of(Integer.class);
            var entered = new CountDownLatch(2);
            var first = threads.submit(
                () -> registry.getOrCreate(
                    a,
                    r -> {
                        entered.countDown();
                        await(entered);
                        return registry.getOrCreate(b, s -> 1).toString();
                    }
                )
            );
            var second = threads.submit(
                () -> registry.getOrCreate(
                    b,
                    r -> {
                        entered.countDown();
                        await(entered);
                        return registry.getOrCreate(a, s -> "2").length();
                    }
                )
            );
            try {
                assertInstanceOf(
                    ServiceResolutionException.class,
                    assertThrows(ExecutionException.class, () -> first.get(3, TimeUnit.SECONDS))
                        .getCause()
                );
                assertInstanceOf(
                    ServiceResolutionException.class,
                    assertThrows(
                        ExecutionException.class,
                        () -> second.get(3, TimeUnit.SECONDS)
                    )
                        .getCause()
                );
                assertTrue(registry.snapshot().isEmpty());
                assertEquals("retry", registry.getOrCreate(a, r -> "retry"));
            } finally {
                first.cancel(true);
                second.cancel(true);
            }
        }
    }

    @Test
    void retiringOwnerDoesNotResurrectInFlightBinding() throws Exception {
        try (var registry = new ServiceContainer();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            Object owner = new Object();
            var key = ServiceKey.of(String.class);
            var old = threads.submit(
                () -> registry.getOrCreate(
                    key,
                    r -> {
                        entered.countDown();
                        await(release);
                        return "retired";
                    },
                    RegistrationOptions.ownedBy(owner)
                )
            );
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertEquals(0, registry.unregisterOwner(owner));
                assertEquals("next", registry.getOrCreate(key, r -> "next"));
            } finally {
                release.countDown();
            }
            assertInstanceOf(
                ServiceResolutionException.class,
                assertThrows(ExecutionException.class, () -> old.get(3, TimeUnit.SECONDS))
                    .getCause()
            );
            assertEquals("next", registry.require(key));
        }
    }

    @Test
    void interruptedWaitDoesNotCancelAnotherCallersFactory() throws Exception {
        try (var registry = new ServiceContainer();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var key = ServiceKey.of(String.class);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var waiterEntered = new CountDownLatch(1);
            var result = new CompletableFuture<Boolean>();
            var owner = threads.submit(
                () -> registry.getOrCreate(
                    key,
                    r -> {
                        entered.countDown();
                        await(release);
                        return "shared";
                    }
                )
            );
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            var waiter = Thread.ofVirtual()
                .start(
                    () -> {
                        waiterEntered.countDown();
                        try {
                            registry.getOrCreate(key, r -> "unexpected duplicate");
                            result.complete(false);
                        } catch (ServiceResolutionException expected) {
                            result.complete(Thread.currentThread().isInterrupted());
                        } catch (Throwable unexpected) {
                            result.completeExceptionally(unexpected);
                        }
                    }
                );
            try {
                assertTrue(waiterEntered.await(3, TimeUnit.SECONDS));
                waiter.interrupt();
                assertTrue(result.get(3, TimeUnit.SECONDS));
            } finally {
                release.countDown();
            }
            assertEquals("shared", owner.get(3, TimeUnit.SECONDS));
            waiter.join(3000);
            assertEquals("shared", registry.require(key));
        }
    }

    @Test
    void closingContainerUnblocksWaitersAndRetiresFactoryWithoutRepublishing() throws Exception {
        var registry = new ServiceContainer();
        try (registry;
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var key = ServiceKey.of(String.class);
            var owner = threads.submit(
                () -> registry.getOrCreate(
                    key,
                    r -> {
                        entered.countDown();
                        await(release);
                        return "should not publish";
                    }
                )
            );
            var waiter = threads.submit(
                () -> {
                    await(entered);
                    return registry.getOrCreate(key, r -> "unexpected duplicate");
                }
            );
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                registry.close();
                assertInstanceOf(
                    IllegalStateException.class,
                    assertThrows(
                        ExecutionException.class,
                        () -> waiter.get(3, TimeUnit.SECONDS)
                    )
                        .getCause()
                );
            } finally {
                release.countDown();
            }
            assertInstanceOf(
                IllegalStateException.class,
                assertThrows(ExecutionException.class, () -> owner.get(3, TimeUnit.SECONDS))
                    .getCause()
            );
            assertThrows(IllegalStateException.class, registry::snapshot);
        }
    }

    @Test
    void atomicSnapshotsRemainConsistentWithConcurrentBatches() throws Exception {
        try (var registry = new ServiceContainer();
            var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var keys = new ArrayList<ServiceKey<Integer>>();
            var base = new ArrayList<ServiceBinding<?>>();
            for (int i = 0; i < 256; i++) {
                var key = ServiceKey.of(Integer.class, "key-" + i);
                keys.add(key);
                base.add(ServiceBinding.of(key, 0));
            }
            registry.replaceAll(base);
            var initial = registry.snapshot();
            var writer = threads.submit(
                () -> {
                    for (int round = 1; round < 100; round++) {
                        var next = new ArrayList<ServiceBinding<?>>();
                        for (var key : keys) {
                            next.add(ServiceBinding.of(key, round));
                        }
                        registry.replaceAll(next);
                    }
                }
            );
            var reader = threads.submit(
                () -> {
                    for (int round = 0; round < 400; round++) {
                        var snapshot = registry.snapshot();
                        assertEquals(256, snapshot.size());
                        var expected = snapshot.get(keys.getFirst()).value();
                        for (var key : keys) {
                            assertEquals(expected, snapshot.get(key).value());
                        }
                    }
                }
            );
            writer.get(5, TimeUnit.SECONDS);
            reader.get(5, TimeUnit.SECONDS);
            assertEquals(0, initial.get(keys.getFirst()).value());
            for (var key : keys) {
                assertEquals(99, registry.unregister(key).orElseThrow());
            }
            assertTrue(registry.snapshot().isEmpty());
        }
    }

    @Test
    void randomizedMutationSnapshotParityUnderCollisionsAndResize() {
        try (var registry = new ServiceContainer()) {
            var expected = new HashMap<ServiceKey<Integer>, Integer>();
            var random = new Random(189);
            var keys = new ArrayList<ServiceKey<Integer>>();
            // "Aa" and "BB" share the same String hash, exercising multi-entry buckets.
            for (int i = 0; i < 1024; i++) {
                var name = new StringBuilder();
                for (int bit = 0; bit < 10; bit++) {
                    name.append((i & (1 << bit)) == 0 ? "Aa" : "BB");
                }
                keys.add(ServiceKey.of(Integer.class, name.toString()));
            }
            for (int i = 0; i < 5000; i++) {
                var key = keys.get(random.nextInt(keys.size()));
                if (random.nextBoolean()) {
                    assertEquals(
                        Optional.ofNullable(expected.put(key, i)),
                        registry.replace(key, i)
                    );
                } else {
                    assertEquals(
                        Optional.ofNullable(expected.remove(key)),
                        registry.unregister(key)
                    );
                }
                if (i % 101 == 0) {
                    var snap = registry.snapshot();
                    assertEquals(expected.size(), snap.size());
                    expected.forEach((k, v) -> assertEquals(v, snap.get(k).value()));
                }
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out awaiting test signal");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
