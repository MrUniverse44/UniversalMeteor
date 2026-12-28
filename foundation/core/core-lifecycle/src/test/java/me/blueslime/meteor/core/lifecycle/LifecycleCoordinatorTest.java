package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class LifecycleCoordinatorTest {
    private static final MeteorIdentity ID = MeteorIdentity.of("suitmc:backend", "4.0.0-SNAPSHOT");
    private static final NamespacedKey CONFIG = key("config"),
        STORAGE = key("storage"),
        PLAYERS = key("players");

    private static NamespacedKey key(String path) {
        return NamespacedKey.of("suitmc", path);
    }

    private static LifecycleCoordinator.Builder builder() {
        return LifecycleCoordinator.builder(ID);
    }

    @FunctionalInterface
    interface Hook {
        void run(LifecycleContext context) throws Exception;
    }

    private static Lifecycle hooks(Hook start, Hook stop) {
        return new Lifecycle() {
            @Override
            public void start(LifecycleContext context) throws Exception {
                start.run(context);
            }

            @Override
            public void stop(LifecycleContext context) throws Exception {
                stop.run(context);
            }
        };
    }

    private static Lifecycle logging(String name, List<String> calls) {
        return hooks(ctx -> calls.add("start " + name), ctx -> calls.add("stop " + name));
    }

    @Test
    void dependencyOrderIsDeterministicAndStopReversesIt() {
        var calls = new ArrayList<String>();
        try (var lifecycle = builder()
            .add(PLAYERS, logging("players", calls), STORAGE)
            .add(STORAGE, logging("storage", calls), CONFIG)
            .add(CONFIG, logging("config", calls))
            .build()) {
            assertEquals(List.of(CONFIG, STORAGE, PLAYERS), lifecycle.startupOrder());
            assertEquals(LifecycleState.NEW, lifecycle.state());
            var running = lifecycle.start();
            assertEquals(LifecycleState.RUNNING, running.state());
            assertSame(running, lifecycle.start()); // no repeated callbacks
            assertEquals(List.of("start config", "start storage", "start players"), calls);
            assertTrue(
                running.components().values().stream()
                    .allMatch(s -> s == LifecycleState.RUNNING)
            );
            var stopped = lifecycle.stop();
            assertEquals(LifecycleState.STOPPED, stopped.state());
            assertSame(stopped, lifecycle.stop());
            assertEquals(
                List.of(
                    "start config",
                    "start storage",
                    "start players",
                    "stop players",
                    "stop storage",
                    "stop config"
                ),
                calls
            );
            assertEquals(LifecycleState.RUNNING, running.state()); // immutable old snapshot
            assertThrows(UnsupportedOperationException.class, () -> running.components().clear());
            assertThrows(
                UnsupportedOperationException.class,
                () -> lifecycle.startupOrder().clear()
            );
            assertThrows(IllegalStateException.class, lifecycle::start);
        }
    }

    @Test
    void independentNodesUseKeyOrderAndSnapshotsExposeActiveTransitions() {
        var a = key("a");
        var b = key("b");
        var c = key("c");
        var ref = new AtomicReference<LifecycleCoordinator>();
        var lifecycle = builder()
            .add(
                c,
                context -> assertEquals(LifecycleState.STARTING, ref.get().state()),
                b
            )
            .add(
                b,
                hooks(
                    ctx -> {
                        var snap = ref.get().snapshot();
                        assertEquals(
                            LifecycleState.RUNNING,
                            snap.components().get(a)
                        );
                        assertEquals(
                            LifecycleState.STARTING,
                            snap.components().get(b)
                        );
                        assertEquals(
                            LifecycleState.NEW,
                            snap.components().get(c)
                        );
                        assertEquals(ID, ctx.identity());
                        assertEquals(b, ctx.component());
                        assertEquals(LifecyclePhase.START, ctx.phase());
                    },
                    ctx -> {
                        assertEquals(LifecyclePhase.STOP, ctx.phase());
                        assertEquals(
                            LifecycleState.STOPPING,
                            ref.get().snapshot().components().get(b)
                        );
                        assertEquals(
                            LifecycleState.STOPPED,
                            ref.get().snapshot().components().get(c)
                        );
                    }
                )
            )
            .add(a, ctx -> {})
            .build();
        ref.set(lifecycle);
        assertEquals(List.of(a, b, c), lifecycle.startupOrder());
        lifecycle.start();
        lifecycle.stop();
    }

    @Test
    void rejectsDuplicateMissingSelfAndCyclesBeforeCallbacks() {
        var calls = new AtomicInteger();
        Lifecycle hook = ctx -> calls.incrementAndGet();
        assertThrows(
            IllegalArgumentException.class,
            () -> builder().add(CONFIG, hook).add(CONFIG, hook).build()
        );
        var missing = assertThrows(
            IllegalArgumentException.class,
            () -> builder().add(STORAGE, hook, CONFIG).build()
        );
        assertTrue(missing.getMessage().contains(CONFIG.toString()));
        assertThrows(IllegalArgumentException.class, () -> builder().add(CONFIG, hook, CONFIG));
        var cycle = assertThrows(
            IllegalArgumentException.class,
            () -> builder()
                .add(CONFIG, hook, STORAGE)
                .add(STORAGE, hook, CONFIG)
                .add(PLAYERS, hook, CONFIG)
                .build()
        );
        assertTrue(cycle.getMessage().contains("cycle"));
        assertTrue(cycle.getMessage().contains(CONFIG.toString()));
        assertTrue(cycle.getMessage().contains(STORAGE.toString()));
        assertEquals(0, calls.get());
    }

    @Test
    void validatesLargeGraphsWithoutRecursiveTraversal() {
        var plan = builder();
        final int count = 3000;
        for (int i = count - 1; i >= 0; i--) {
            var id = key("node/" + i);
            if (i == 0) {
                plan.add(id, ctx -> {});
            } else {
                plan.add(id, ctx -> {}, key("node/" + (i - 1)));
            }
        }
        var lifecycle = plan.build();
        assertEquals(count, lifecycle.startupOrder().size());
        assertEquals(key("node/0"), lifecycle.startupOrder().getFirst());
        assertEquals(key("node/2999"), lifecycle.startupOrder().getLast());
    }

    @Test
    void partialStartupRollsBackFailedNodeAndItsPrerequisitesInReverseOrder() {
        var calls = new ArrayList<String>();
        var root = new IOException("failed to connect");
        var lifecycle = builder()
            .add(
                CONFIG,
                hooks(
                    ctx -> {
                        calls.add("start config");
                        ctx.defer("file", () -> calls.add("close file"));
                    },
                    ctx -> calls.add("stop config")
                )
            )
            .add(
                STORAGE,
                hooks(
                    ctx -> {
                        calls.add("start storage");
                        ctx.defer("pool", () -> calls.add("close pool"));
                        ctx.defer("session", () -> calls.add("close session"));
                        throw root;
                    },
                    ctx -> calls.add("stop storage")
                ),
                CONFIG
            )
            .add(PLAYERS, logging("players", calls), STORAGE)
            .build();
        var failure = assertThrows(LifecycleException.class, lifecycle::start);
        assertSame(root, failure.getCause());
        assertEquals(LifecyclePhase.START, failure.failures().getFirst().phase());
        assertEquals(
            List.of(
                "start config",
                "start storage",
                "stop storage",
                "close session",
                "close pool",
                "stop config",
                "close file"
            ),
            calls
        );
        assertEquals(LifecycleState.FAILED, lifecycle.state());
        assertEquals(
            Map.of(
                CONFIG,
                LifecycleState.STOPPED,
                STORAGE,
                LifecycleState.FAILED,
                PLAYERS,
                LifecycleState.NEW
            ),
            lifecycle.snapshot().components()
        );
        assertEquals(failure.failures(), lifecycle.snapshot().failures());
        lifecycle.close(); // terminal: no second cleanup
        assertEquals(7, calls.size());
        assertThrows(IllegalStateException.class, lifecycle::start);
    }

    @Test
    void aggregatesStartupRollbackAndResourceFailuresWithoutSkippingOtherCleanup() {
        var calls = new ArrayList<String>();
        var start = new IOException("start");
        var stop = new IOException("stop");
        var close = new IOException("close");
        var lifecycle = builder()
            .add(
                CONFIG,
                hooks(
                    ctx -> ctx.defer("config", () -> calls.add("close config")),
                    ctx -> calls.add("stop config")
                )
            )
            .add(
                STORAGE,
                hooks(
                    ctx -> {
                        ctx.defer("last", () -> calls.add("close last"));
                        ctx.defer(
                            "broken",
                            () -> {
                                calls.add("close broken");
                                throw close;
                            }
                        );
                        throw start;
                    },
                    ctx -> {
                        calls.add("stop storage");
                        throw stop;
                    }
                ),
                CONFIG
            )
            .build();
        var failure = assertThrows(LifecycleException.class, lifecycle::start);
        assertSame(start, failure.getCause());
        assertArrayEquals(new Throwable[] { stop, close }, failure.getSuppressed());
        assertEquals(
            List.of(LifecyclePhase.START, LifecyclePhase.STOP, LifecyclePhase.RESOURCE_CLOSE),
            failure.failures().stream().map(LifecycleFailure::phase).toList()
        );
        assertEquals("close resource broken", failure.failures().getLast().operation());
        assertEquals(
            List.of(
                "stop storage",
                "close broken",
                "close last",
                "stop config",
                "close config"
            ),
            calls
        );
        assertEquals(LifecycleState.STOPPED, lifecycle.snapshot().components().get(CONFIG));
    }

    @Test
    void normalStopFailureStillClosesResourcesAndStopsPrerequisites() {
        var calls = new ArrayList<String>();
        var lifecycle = builder()
            .add(CONFIG, logging("config", calls))
            .add(
                STORAGE,
                hooks(
                    ctx -> ctx.defer("pool", () -> calls.add("close pool")),
                    ctx -> {
                        throw new IOException("stop");
                    }
                ),
                CONFIG
            )
            .build();
        lifecycle.start();
        var failure = assertThrows(LifecycleException.class, lifecycle::stop);
        assertEquals(List.of("start config", "close pool", "stop config"), calls);
        assertEquals(1, failure.failures().size());
        assertEquals(LifecycleState.FAILED, lifecycle.state());
        assertEquals(LifecycleState.FAILED, lifecycle.snapshot().components().get(STORAGE));
        lifecycle.stop();
        assertEquals(3, calls.size());
    }

    @Test
    void ownsResourcesByIdentityAcrossComponentsAndReturnsOriginalObject() {
        var closed = new AtomicInteger();
        AutoCloseable shared = closed::incrementAndGet;
        var lifecycle = builder()
            .add(CONFIG, ctx -> assertSame(shared, ctx.own("shared", shared)))
            .add(STORAGE, ctx -> ctx.own("duplicate", shared), CONFIG)
            .build();
        var failure = assertThrows(LifecycleException.class, lifecycle::start);
        assertInstanceOf(IllegalArgumentException.class, failure.getCause());
        assertEquals(1, closed.get());
    }

    @Test
    void ownOnlyDuringStartOnCallbackThreadAndContextExpires() throws Exception {
        var ref = new AtomicReference<LifecycleContext>();
        var closeCalls = new AtomicInteger();
        var lifecycle = builder()
            .add(
                CONFIG,
                hooks(
                    ctx -> {
                        ref.set(ctx);
                        try (var worker = Executors.newVirtualThreadPerTaskExecutor()) {
                            var future = worker.submit(
                                () -> assertThrows(
                                    IllegalStateException.class,
                                    () -> ctx.defer(
                                        "wrong-thread",
                                        closeCalls::incrementAndGet
                                    )
                                )
                            );
                            future.get(2, TimeUnit.SECONDS);
                        }
                        ctx.defer("actual", closeCalls::incrementAndGet);
                    },
                    ctx -> assertThrows(
                        IllegalStateException.class,
                        () -> ctx.defer(
                            "stop-scope",
                            closeCalls::incrementAndGet
                        )
                    )
                )
            )
            .build();
        lifecycle.start();
        assertThrows(
            IllegalStateException.class,
            () -> ref.get().defer("expired", closeCalls::incrementAndGet)
        );
        assertThrows(IllegalStateException.class, () -> ref.get().remainingTime());
        lifecycle.stop();
        assertEquals(1, closeCalls.get());
    }

    @Test
    void reentrantMutationFailsWithoutDeadlock() {
        var ref = new AtomicReference<LifecycleCoordinator>();
        var calls = new AtomicInteger();
        var lifecycle = builder()
            .add(
                CONFIG,
                hooks(
                    ctx -> {
                        assertThrows(
                            IllegalStateException.class,
                            ref.get()::start
                        );
                        assertThrows(
                            IllegalStateException.class,
                            ref.get()::stop
                        );
                        calls.incrementAndGet();
                    },
                    ctx -> {
                        assertThrows(
                            IllegalStateException.class,
                            ref.get()::close
                        );
                        calls.incrementAndGet();
                    }
                )
            )
            .build();
        ref.set(lifecycle);
        lifecycle.start();
        lifecycle.close();
        assertEquals(2, calls.get());
    }

    @Test
    void concurrentMutationFailsFastWhileSnapshotRemainsReadable() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var caller = new AtomicReference<Thread>();
        var lifecycle = builder()
            .add(
                CONFIG,
                ctx -> {
                    caller.set(Thread.currentThread());
                    entered.countDown();
                    if (!release.await(3, TimeUnit.SECONDS)) {
                        throw new AssertionError("test release not signaled");
                    }
                }
            )
            .build();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = executor.submit(lifecycle::start);
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertEquals(LifecycleState.STARTING, lifecycle.snapshot().state());
                assertThrows(IllegalStateException.class, lifecycle::stop);
                assertThrows(IllegalStateException.class, lifecycle::start);
                assertTrue(caller.get().isVirtual());
            } finally {
                release.countDown();
            }
            assertEquals(LifecycleState.RUNNING, start.get(3, TimeUnit.SECONDS).state());
        }
        lifecycle.stop();
    }

    @Test
    void interruptDuringStartupDoesNotSkipRollbackAndRestoresInterruptStatus() {
        var stopped = new AtomicBoolean();
        var lifecycle = builder()
            .add(
                CONFIG,
                hooks(
                    ctx -> {
                        Thread.currentThread().interrupt();
                        ctx.checkpoint();
                    },
                    ctx -> {
                        assertFalse(Thread.currentThread().isInterrupted());
                        stopped.set(true);
                    }
                )
            )
            .build();
        try {
            var failure = assertThrows(LifecycleException.class, lifecycle::start);
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(stopped.get());
            assertTrue(Thread.currentThread().isInterrupted());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void interruptedStopStillReleasesEverythingAndRestoresStatus() {
        var closed = new AtomicInteger();
        var lifecycle = builder().add(CONFIG, ctx -> ctx.defer("cleanup", closed::incrementAndGet)).build();
        lifecycle.start();
        try {
            Thread.currentThread().interrupt();
            lifecycle.stop();
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(1, closed.get());
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    void cooperativeStartAndStopDeadlinesUseMonotonicClock() {
        var nanos = new AtomicLong(100L);
        var timeouts = new LifecycleTimeouts(Duration.ofNanos(10), Duration.ofNanos(10));
        var calls = new ArrayList<String>();
        var component = LifecycleComponent.of(
            CONFIG,
            hooks(
                ctx -> {
                    assertEquals(Duration.ofNanos(10), ctx.remainingTime());
                    ctx.defer(
                        "resource",
                        () -> calls.add("close resource")
                    );
                    nanos.addAndGet(10);
                    ctx.checkpoint();
                },
                ctx -> {
                    calls.add("stop config");
                    nanos.addAndGet(11);
                }
            )
        )
            .withTimeouts(timeouts);
        var lifecycle = builder().add(component).build(nanos::get);
        var failure = assertThrows(LifecycleException.class, lifecycle::start);
        assertEquals(2, failure.failures().size());
        assertInstanceOf(LifecycleTimeoutException.class, failure.getCause());
        assertInstanceOf(LifecycleTimeoutException.class, failure.getSuppressed()[0]);
        assertEquals(List.of("stop config", "close resource"), calls);
    }

    @Test
    void resourceTimeoutRecordedButOtherClosersStillRun() {
        var nanos = new AtomicLong();
        var calls = new ArrayList<String>();
        var component = LifecycleComponent.of(
            CONFIG,
            ctx -> {
                ctx.defer("remaining", () -> calls.add("remaining"));
                ctx.defer(
                    "slow",
                    () -> {
                        calls.add("slow");
                        nanos.addAndGet(15);
                    }
                );
            }
        )
            .withTimeouts(
                new LifecycleTimeouts(Duration.ofNanos(10), Duration.ofNanos(10))
            );
        var lifecycle = builder().add(component).build(nanos::get);
        lifecycle.start();
        var failure = assertThrows(LifecycleException.class, lifecycle::stop);
        assertEquals(List.of("slow", "remaining"), calls);
        assertEquals(LifecyclePhase.RESOURCE_CLOSE, failure.failures().getFirst().phase());
        assertInstanceOf(LifecycleTimeoutException.class, failure.getCause());
    }

    @Test
    void stopBeforeStartAndEmptyGraphsAreSafe() {
        var called = new AtomicBoolean();
        var lifecycle = builder().add(CONFIG, ctx -> called.set(true)).build();
        lifecycle.close();
        lifecycle.close();
        assertFalse(called.get());
        assertEquals(LifecycleState.STOPPED, lifecycle.state());
        assertThrows(IllegalStateException.class, lifecycle::start);
        try (var empty = builder().build()) {
            assertEquals(LifecycleState.RUNNING, empty.start().state());
            assertEquals(List.of(), empty.startupOrder());
        }
    }

    @Test
    void componentCopiesDependencySetAndValidatesTimeouts() {
        var mutable = new HashSet<>(Set.of(CONFIG));
        var component = new LifecycleComponent(STORAGE, ctx -> {}, mutable, LifecycleTimeouts.DEFAULT);
        mutable.clear();
        assertEquals(Set.of(CONFIG), component.dependencies());
        assertThrows(UnsupportedOperationException.class, () -> component.dependencies().clear());
        assertThrows(
            IllegalArgumentException.class,
            () -> new LifecycleTimeouts(Duration.ZERO, Duration.ofSeconds(1))
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new LifecycleTimeouts(Duration.ofSeconds(1), Duration.ofSeconds(-1))
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new LifecycleTimeouts(
                Duration.ofDays(Long.MAX_VALUE / 86400),
                Duration.ofSeconds(1)
            )
        );
    }

    @Test
    void separateCoordinatorsCanOwnTheSameIdsWithoutSharedState() {
        var stoppedA = new AtomicInteger();
        var stoppedB = new AtomicInteger();
        var a = builder().add(CONFIG, ctx -> ctx.defer("a", stoppedA::incrementAndGet)).build();
        var b = builder().add(CONFIG, ctx -> ctx.defer("b", stoppedB::incrementAndGet)).build();
        a.start();
        b.start();
        a.stop();
        assertEquals(1, stoppedA.get());
        assertEquals(0, stoppedB.get());
        assertEquals(LifecycleState.RUNNING, b.state());
        b.stop();
        assertEquals(1, stoppedB.get());
    }

    @Test
    void interruptBeforeStartupPreventsEnteringHook() {
        var called = new AtomicInteger();
        var lifecycle = builder()
            .add(
                CONFIG,
                hooks(
                    ctx -> called.incrementAndGet(),
                    ctx -> called.incrementAndGet()
                )
            )
            .build();
        try {
            Thread.currentThread().interrupt();
            var failure = assertThrows(LifecycleException.class, lifecycle::start);
            assertInstanceOf(InterruptedException.class, failure.getCause());
            assertTrue(Thread.currentThread().isInterrupted());
            assertEquals(0, called.get());
            assertEquals(LifecycleState.FAILED, lifecycle.state());
        } finally {
            Thread.interrupted();
        }
    }
}
