package me.blueslime.meteor.core.time;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class TimerSchedulerTest {
    static final Duration WAIT = Duration.ofSeconds(5);
    static final NamespacedKey OWNER = NamespacedKey.parse("demo:timers");
    static final Duration DELAY = Duration.ofHours(1);

    static void await(BooleanSupplier condition) throws InterruptedException {
        var budget = Deadline.after(WAIT);
        while (!condition.getAsBoolean()) {
            assertFalse(budget.isExpired(), "Timed out observing timer state");
            Thread.sleep(Duration.ofMillis(1));
        }
    }

    static void latch(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "Latch timed out");
    }

    static TaskExecutor workers() {
        return TaskExecutor.io("timed", TaskLimits.of(2, 8));
    }

    static void uncooperative(CountDownLatch release) {
        boolean interrupted = false;
        try {
            for (;;) {
                try {
                    if (!release.await(8, TimeUnit.SECONDS)) {
                        throw new AssertionError("Release timeout");
                    }
                    return;
                } catch (InterruptedException ex) {
                    interrupted = true;
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Test
    void oneShotDispatchesOnBorrowedWorkerAndRetires() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("control", executor, TimerLimits.of(4));
            var scope = scheduler.openScope(OWNER)) {
            var handle = scope.schedule(
                Duration.ZERO,
                token -> {
                    assertTrue(Thread.currentThread().isVirtual());
                    assertTrue(
                        Thread.currentThread().getName().startsWith("timed-io-")
                    );
                    return 12;
                }
            );
            await(() -> handle.snapshot().terminal());
            assertEquals(TimerState.COMPLETED, handle.snapshot().state());
            assertEquals(1, handle.snapshot().acceptedExecutions());
            assertEquals(1, handle.snapshot().successfulExecutions());
            await(() -> scheduler.outstanding() == 0);
            assertFalse(handle.cancel());
        }
    }

    @Test
    void pendingTimersConsumeBoundAndCancellationReleasesImmediately() {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(1));
            var scope = scheduler.openScope(OWNER)) {
            var pending = scope.schedule(DELAY, () -> fail("Must not run"));
            assertEquals(TimerState.WAITING, pending.snapshot().state());
            assertEquals(0, executor.snapshot().outstanding());
            assertThrows(RejectedExecutionException.class, () -> scope.schedule(DELAY, () -> {}));
            assertTrue(pending.cancel());
            assertFalse(pending.cancel());
            assertEquals(TimerState.CANCELLED, pending.snapshot().state());
            assertEquals(0, scheduler.outstanding());
            assertEquals(TimerState.WAITING, scope.schedule(DELAY, () -> {}).snapshot().state());
        }
    }

    @Test
    void fixedDelayRepeatsWithoutOverlapAndWaitsAfterCompletion() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4));
            var scope = scheduler.openScope(OWNER)) {
            var active = new AtomicInteger();
            var iterations = new AtomicInteger();
            var previousEnd = new AtomicLong();
            var period = Duration.ofMillis(20);
            var handle = scope.repeat(
                Duration.ZERO,
                period,
                RepeatMode.FIXED_DELAY,
                token -> {
                    assertEquals(1, active.incrementAndGet());
                    try {
                        int n = iterations.incrementAndGet();
                        if (n > 1) {
                            assertTrue(
                                System.nanoTime() - previousEnd.get() >= period.toNanos()
                            );
                        }
                        Thread.sleep(Duration.ofMillis(35));
                        previousEnd.set(System.nanoTime());
                    } finally {
                        active.decrementAndGet();
                    }
                    return null;
                }
            );
            await(
                () -> handle.snapshot().successfulExecutions() >= 3
                    || handle.snapshot().terminal()
            );
            assertFalse(
                handle.snapshot().terminal(),
                () -> String.valueOf(handle.snapshot().failure())
            );
            assertTrue(handle.cancel());
            await(() -> handle.snapshot().terminal());
            assertEquals(TimerState.CANCELLED, handle.snapshot().state());
            assertEquals(0, handle.snapshot().skippedTicks());
            assertEquals(0, active.get());
        }
    }

    @Test
    void fixedRateSkipsMissedTicksWithoutCatchupBurst() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4));
            var scope = scheduler.openScope(OWNER)) {
            var iterations = new AtomicInteger();
            var active = new AtomicInteger();
            var handle = scope.repeat(
                Duration.ZERO,
                Duration.ofMillis(10),
                RepeatMode.FIXED_RATE_SKIP_MISSED,
                token -> {
                    assertEquals(1, active.incrementAndGet());
                    try {
                        if (iterations.incrementAndGet() == 1) {
                            Thread.sleep(Duration.ofMillis(85));
                        }
                    } finally {
                        active.decrementAndGet();
                    }
                    return null;
                }
            );
            await(
                () -> handle.snapshot().successfulExecutions() >= 2
                    || handle.snapshot().terminal()
            );
            assertFalse(handle.snapshot().terminal());
            assertTrue(handle.snapshot().skippedTicks() >= 5, handle.snapshot().toString());
            handle.cancel();
            await(() -> handle.snapshot().terminal());
            assertEquals(TimerState.CANCELLED, handle.snapshot().state());
        }
    }

    @Test
    void periodicFailureStopsAndRetainsOriginalThrowable() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4));
            var scope = scheduler.openScope(OWNER)) {
            var cause = new IOException("broken refresh");
            var handle = scope.repeat(
                Duration.ZERO,
                Duration.ofMillis(1),
                RepeatMode.FIXED_DELAY,
                token -> {
                    throw cause;
                }
            );
            await(() -> handle.snapshot().terminal());
            assertEquals(TimerState.FAILED, handle.snapshot().state());
            assertSame(cause, handle.snapshot().failure());
            assertEquals(1, handle.snapshot().acceptedExecutions());
            assertEquals(0, handle.snapshot().successfulExecutions());
        }
    }

    @Test
    void saturationFailsExplicitlyWithoutRunningOnTimerThread() throws Exception {
        try (var executor = TaskExecutor.io("full", TaskLimits.of(1, 1));
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4));
            var scope = scheduler.openScope(OWNER)) {
            var hold = new CountDownLatch(1);
            var occupying = executor.submit(
                token -> {
                    hold.await();
                    return null;
                }
            );
            try {
                var handle = scope.schedule(Duration.ZERO, () -> fail("Rejected work ran"));
                await(() -> handle.snapshot().terminal());
                assertEquals(TimerState.FAILED, handle.snapshot().state());
                assertInstanceOf(RejectedExecutionException.class, handle.snapshot().failure());
                assertEquals(0, handle.snapshot().acceptedExecutions());
            } finally {
                hold.countDown();
            }
            occupying.await(WAIT).orThrow();
        }
    }

    @Test
    void scopesWithSameOwnerAreIndependentAndCloseDoesNotCloseExecutor() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4))) {
            var a = scheduler.openScope(OWNER);
            var b = scheduler.openScope(OWNER);
            var aPending = a.schedule(DELAY, () -> fail("Must not run"));
            var bPending = b.schedule(DELAY, () -> fail("Must not run"));
            a.close();
            assertTrue(a.isClosed());
            assertEquals(TimerState.CANCELLED, aPending.snapshot().state());
            assertEquals(TimerState.WAITING, bPending.snapshot().state());
            assertThrows(RejectedExecutionException.class, () -> a.schedule(DELAY, () -> {}));
            scheduler.close();
            assertTrue(scheduler.isTerminated());
            assertEquals(TimerState.CANCELLED, bPending.snapshot().state());
            assertEquals(7, executor.submit(token -> 7).await(WAIT).orThrow());
        }
    }

    @Test
    void cancellingRunningTimerRetainsSlotUntilPhysicalExit() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(1));
            var scope = scheduler.openScope(OWNER)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var handle = scope.schedule(
                Duration.ZERO,
                token -> {
                    entered.countDown();
                    uncooperative(release);
                    assertTrue(token.isCancellationRequested());
                    return null;
                }
            );
            try {
                latch(entered);
                assertTrue(handle.cancel());
                assertEquals(TimerState.CANCELLING, handle.snapshot().state());
                assertThrows(
                    RejectedExecutionException.class,
                    () -> scope.schedule(DELAY, () -> {})
                );
            } finally {
                release.countDown();
            }
            await(() -> handle.snapshot().terminal());
            assertEquals(TimerState.CANCELLED, handle.snapshot().state());
            await(() -> scheduler.outstanding() == 0);
            assertEquals(0, executor.snapshot().outstanding());
        }
    }

    @Test
    void scopeCloseTimeoutIsExplicitAndCloseCanBeRetried() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler(
                "timer",
                executor,
                new TimerLimits(4, Duration.ofMillis(50))
            )) {
            var scope = scheduler.openScope(OWNER);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var running = scope.schedule(
                Duration.ZERO,
                token -> {
                    entered.countDown();
                    uncooperative(release);
                    return null;
                }
            );
            try {
                latch(entered);
                assertThrows(TimerShutdownException.class, scope::close);
                assertTrue(scope.isClosed());
                assertEquals(TimerState.CANCELLING, running.snapshot().state());
                assertFalse(scope.awaitTermination(Duration.ZERO));
            } finally {
                release.countDown();
            }
            assertTrue(scope.awaitTermination(WAIT));
            scope.close();
            assertEquals(TimerState.CANCELLED, running.snapshot().state());
        }
    }

    @Test
    void closingScopeInterruptsIterationAndPreventsFurtherFirings() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4))) {
            var scope = scheduler.openScope(OWNER);
            var entered = new CountDownLatch(1);
            var handle = scope.repeat(
                Duration.ZERO,
                Duration.ofMillis(1),
                RepeatMode.FIXED_DELAY,
                token -> {
                    entered.countDown();
                    new CountDownLatch(1).await();
                    return null;
                }
            );
            latch(entered);
            scope.close();
            assertEquals(TimerState.CANCELLED, handle.snapshot().state());
            assertInstanceOf(InterruptedException.class, handle.snapshot().failure());
            assertEquals(1, handle.snapshot().acceptedExecutions());
            assertEquals(0, scope.outstanding());
        }
    }

    @Test
    void invalidInputsAndPostShutdownAdmissionAreRejected() {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(4))) {
            var scope = scheduler.openScope(OWNER);
            assertThrows(
                IllegalArgumentException.class,
                () -> scope.schedule(Duration.ofNanos(-1), () -> {})
            );
            assertThrows(
                IllegalArgumentException.class,
                () -> scope.repeat(
                    Duration.ZERO,
                    Duration.ZERO,
                    RepeatMode.FIXED_DELAY,
                    () -> {}
                )
            );
            assertThrows(
                NullPointerException.class,
                () -> scope.repeat(Duration.ZERO, DELAY, null, () -> {})
            );
            assertThrows(IllegalStateException.class, () -> scope.awaitTermination(Duration.ZERO));
            scheduler.shutdown();
            assertThrows(RejectedExecutionException.class, () -> scheduler.openScope(OWNER));
            assertThrows(RejectedExecutionException.class, () -> scope.schedule(DELAY, () -> {}));
        }
    }

    @Test
    void concurrentSchedulingCancellationAndShutdownLeavesNoRegistrations() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(32));
            var callers = Executors.newVirtualThreadPerTaskExecutor()) {
            var scope = scheduler.openScope(OWNER);
            var gate = new CountDownLatch(1);
            var handles = new ConcurrentLinkedQueue<TimerHandle>();
            var operations = new ArrayList<Future<?>>();
            for (int i = 0; i < 5; i++) {
                operations.add(
                    callers.submit(
                        () -> {
                            latch(gate);
                            for (int j = 0; j < 100; j++) {
                                try {
                                    var handle = scope.schedule(Duration.ZERO, () -> {});
                                    handles.add(handle);
                                    if (j % 2 == 0) {
                                        handle.cancel();
                                    }
                                } catch (RejectedExecutionException expected) {
                                    /* bounded or closed */
                                }
                            }
                            return null;
                        }
                    )
                );
            }
            var existing = scope.schedule(DELAY, () -> {});
            operations.add(
                callers.submit(
                    () -> {
                        latch(gate);
                        scheduler.shutdown();
                        return null;
                    }
                )
            );
            gate.countDown();
            for (var future : operations) {
                future.get(5, TimeUnit.SECONDS);
            }
            scheduler.close();
            assertTrue(scheduler.isTerminated());
            assertEquals(0, scope.outstanding());
            assertEquals(0, scheduler.outstanding());
            assertEquals(TimerState.CANCELLED, existing.snapshot().state());
            assertTrue(handles.stream().allMatch(h -> h.snapshot().terminal()));
        }
    }

    @Test
    void timerControlDoesNotRetainCancelledLongDelaysOrModuleContext() throws Exception {
        try (var executor = workers();
            var scheduler = new TimerScheduler("timer", executor, TimerLimits.of(1));
            var scope = scheduler.openScope(OWNER);
            var module = new java.net.URLClassLoader(
                new java.net.URL[0],
                getClass().getClassLoader()
            )) {
            var caller = Thread.currentThread();
            var previous = caller.getContextClassLoader();
            try {
                caller.setContextClassLoader(module);
                for (int i = 0; i < 500; i++) {
                    assertTrue(scope.schedule(DELAY, () -> {}).cancel());
                }
                var control = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> t.getName().equals("timer-timer-0") && t.isAlive())
                    .findFirst()
                    .orElseThrow();
                assertSame(TimerScheduler.class.getClassLoader(), control.getContextClassLoader());
                assertEquals(0, scheduler.outstanding());
                assertEquals(0, scheduler.queuedControlTasks());
                assertEquals(0, executor.snapshot().outstanding());
            } finally {
                caller.setContextClassLoader(previous);
            }
        }
    }
}
