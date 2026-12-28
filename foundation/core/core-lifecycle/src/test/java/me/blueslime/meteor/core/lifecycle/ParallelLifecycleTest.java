package me.blueslime.meteor.core.lifecycle;

import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ParallelLifecycleTest {
    private static final NamespacedKey A = NamespacedKey.parse("test:a");
    private static final NamespacedKey B = NamespacedKey.parse("test:b");
    private static final NamespacedKey C = NamespacedKey.parse("test:c");
    private static final MeteorIdentity ID = MeteorIdentity.of("test:runtime", "4.0.0");

    @Test
    void independentOptInHooksOverlapButDependentNativeHookAndCleanupStayOnCaller() {
        Thread caller = Thread.currentThread();
        var allEntered = new CountDownLatch(2);
        var starts = new AtomicInteger();
        var stopped = new ArrayList<NamespacedKey>();
        var closed = new AtomicInteger();
        try (var lifecycle = LifecycleCoordinator.builder(ID)
            .parallelStartLimit(2)
            .add(parallel(A, allEntered, starts, stopped, closed, caller, false))
            .add(parallel(B, allEntered, starts, stopped, closed, caller, false))
            .add(
                C,
                context -> {
                    assertSame(caller, Thread.currentThread());
                    assertEquals(2, starts.get());
                },
                A,
                B
            )
            .build()) {
            assertEquals(LifecycleState.RUNNING, lifecycle.start().state());
        }
        assertEquals(List.of(B, A), stopped);
        assertEquals(2, closed.get());
    }

    @Test
    void failedWaveJoinsAllSiblingsBeforeRollbackAndDoesNotStartDependents() {
        var allEntered = new CountDownLatch(2);
        var starts = new AtomicInteger();
        var stopped = new ArrayList<NamespacedKey>();
        var closed = new AtomicInteger();
        var downstream = new AtomicBoolean();
        var lifecycle = LifecycleCoordinator.builder(ID)
            .parallelStartLimit(2)
            .add(
                parallel(
                    A,
                    allEntered,
                    starts,
                    stopped,
                    closed,
                    Thread.currentThread(),
                    true
                )
            )
            .add(
                parallel(
                    B,
                    allEntered,
                    starts,
                    stopped,
                    closed,
                    Thread.currentThread(),
                    false
                )
            )
            .add(C, ctx -> downstream.set(true), A, B)
            .build();
        var failure = assertThrows(LifecycleException.class, lifecycle::start);
        assertEquals("test failure", failure.getCause().getMessage());
        assertEquals(2, starts.get());
        assertFalse(downstream.get());
        assertEquals(List.of(B, A), stopped);
        assertEquals(2, closed.get());
        assertEquals(LifecycleState.FAILED, lifecycle.state());
    }

    @Test
    void disabledParallelismDoesNotMoveCallbacksToWorkers() {
        Thread caller = Thread.currentThread();
        try (var lifecycle = LifecycleCoordinator.builder(ID)
            .parallelStartLimit(1)
            .add(
                LifecycleComponent.of(
                    A,
                    ctx -> assertSame(caller, Thread.currentThread())
                )
                    .withParallelStart()
            )
            .add(
                LifecycleComponent.of(
                    B,
                    ctx -> assertSame(caller, Thread.currentThread())
                )
                    .withParallelStart()
            )
            .build()) {
            lifecycle.start();
        }
    }

    @Test
    void callerInterruptJoinsWaveAndRestoresInterruptAfterCleanup() throws Exception {
        var both = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var stopped = new AtomicInteger();
        Lifecycle hook = new Lifecycle() {
            @Override
            public void start(LifecycleContext context) throws Exception {
                both.countDown();
                assertTrue(release.await(4, TimeUnit.SECONDS));
                context.defer("resource", stopped::incrementAndGet);
            }

            @Override
            public void stop(LifecycleContext context) {
                assertFalse(Thread.currentThread().isInterrupted());
            }
        };
        var lifecycle = LifecycleCoordinator.builder(ID)
            .parallelStartLimit(2)
            .add(LifecycleComponent.of(A, hook).withParallelStart())
            .add(LifecycleComponent.of(B, hook).withParallelStart())
            .build();
        var failure = new AtomicReference<Throwable>();
        var caller = Thread.ofVirtual()
            .start(
                () -> {
                    try {
                        lifecycle.start();
                        failure.set(new AssertionError("Expected interruption"));
                    } catch (LifecycleException expected) {
                        if (!Thread.currentThread().isInterrupted()) {
                            failure.set(new AssertionError("Interrupt lost"));
                        }
                    } catch (Throwable ex) {
                        failure.set(ex);
                    }
                }
            );
        try {
            assertTrue(both.await(3, TimeUnit.SECONDS));
            caller.interrupt();
            assertEquals(0, stopped.get());
        } finally {
            release.countDown();
        }
        caller.join(5000);
        assertFalse(caller.isAlive());
        assertNull(failure.get());
        assertEquals(2, stopped.get());
    }

    private static LifecycleComponent parallel(
        NamespacedKey id,
        CountDownLatch entered,
        AtomicInteger starts,
        List<NamespacedKey> stopped,
        AtomicInteger closed,
        Thread caller,
        boolean fail
    ) {
        return LifecycleComponent.of(
            id,
            new Lifecycle() {
                @Override
                public void start(LifecycleContext ctx) throws Exception {
                    assertNotSame(caller, Thread.currentThread());
                    assertTrue(Thread.currentThread().isVirtual());
                    ctx.defer("resource", closed::incrementAndGet);
                    entered.countDown();
                    assertTrue(entered.await(3, TimeUnit.SECONDS));
                    starts.incrementAndGet();
                    if (fail) {
                        throw new IllegalStateException("test failure");
                    }
                }

                @Override
                public void stop(LifecycleContext ctx) {
                    assertSame(caller, Thread.currentThread());
                    assertEquals(2, starts.get());
                    stopped.add(id);
                }
            }
        )
            .withParallelStart();
    }
}
