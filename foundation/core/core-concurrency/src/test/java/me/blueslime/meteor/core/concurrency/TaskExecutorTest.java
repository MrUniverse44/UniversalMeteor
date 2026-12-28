package me.blueslime.meteor.core.concurrency;

import me.blueslime.meteor.core.api.NamespacedKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class TaskExecutorTest {
    private static final Duration WAIT = Duration.ofSeconds(5);
    private static final NamespacedKey OWNER = NamespacedKey.parse("demo:players");

    private static void waitFor(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for latch");
    }

    private static void ignoreInterruptUntil(CountDownLatch latch) {
        boolean interrupted = false;
        try {
            while (true) {
                try {
                    if (!latch.await(8, TimeUnit.SECONDS)) {
                        throw new AssertionError("Release latch timed out");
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

    private static TaskExecutor io(int parallelism, int max) {
        return TaskExecutor.io("test", new TaskLimits(parallelism, max, WAIT));
    }

    private static void verifyAccounting(TaskExecutorSnapshot s) {
        assertTrue(s.active() <= s.limits().parallelism(), s.toString());
        assertTrue(s.outstanding() <= s.limits().maxOutstanding(), s.toString());
        assertEquals(
            s.accepted(),
            s.succeeded() + s.failed() + s.cancelled() + s.outstanding(),
            s.toString()
        );
    }

    @Test
    void ioUsesVirtualThreadsAndCpuUsesNamedPlatformThreads() throws Exception {
        var inherited = new InheritableThreadLocal<String>();
        inherited.set("must-not-leak");
        try (var io = io(2, 4);
            var cpu = TaskExecutor.cpu("calculation", TaskLimits.of(1, 2))) {
            var virtual = io.submit(
                token -> {
                    assertNull(inherited.get());
                    return Thread.currentThread().isVirtual();
                }
            );
            var platform = cpu.submit(
                token -> {
                    assertFalse(Thread.currentThread().isVirtual());
                    assertNull(inherited.get());
                    return Thread.currentThread().getName();
                }
            );
            assertTrue(virtual.await(WAIT).orThrow());
            assertTrue(platform.await(WAIT).orThrow().startsWith("calculation-cpu-"));
            assertNull(io.execute(() -> {}).await(WAIT).orThrow());
            verifyAccounting(io.snapshot());
            verifyAccounting(cpu.snapshot());
        } finally {
            inherited.remove();
        }
    }

    @Test
    void sharedCpuWorkersRestoreCoreContextClassLoaderBetweenActivations() throws Exception {
        var coreLoader = TaskExecutor.class.getClassLoader();
        var caller = Thread.currentThread();
        var original = caller.getContextClassLoader();
        try (var module = new java.net.URLClassLoader(new java.net.URL[0], coreLoader);
            var cpu = TaskExecutor.cpu("tccl", TaskLimits.of(1, 3));
            var io = io(1, 1)) {
            caller.setContextClassLoader(module);
            var first = cpu.submit(
                token -> {
                    assertSame(
                        coreLoader,
                        Thread.currentThread().getContextClassLoader()
                    );
                    Thread.currentThread().setContextClassLoader(module);
                    return Thread.currentThread();
                }
            );
            var oldThread = first.await(WAIT).orThrow();
            var next = cpu.submit(
                token -> {
                    assertSame(
                        coreLoader,
                        Thread.currentThread().getContextClassLoader()
                    );
                    return Thread.currentThread();
                }
            );
            assertSame(oldThread, next.await(WAIT).orThrow());
            assertSame(
                coreLoader,
                io.submit(token -> Thread.currentThread().getContextClassLoader())
                    .await(WAIT)
                    .orThrow()
            );
            assertSame(module, caller.getContextClassLoader());
        } finally {
            caller.setContextClassLoader(original);
        }
    }

    @Test
    void boundedAdmissionQueuesAndRejectsWithoutCallerRuns() throws Exception {
        for (var kind : TaskExecutor.Kind.values()) {
            var limits = new TaskLimits(1, 2, WAIT);
            var executor = kind == TaskExecutor.Kind.IO
                ? TaskExecutor.io("io", limits)
                : TaskExecutor.cpu("cpu", limits);
            try (executor) {
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var caller = Thread.currentThread();
                var first = executor.submit(
                    token -> {
                        assertNotSame(caller, Thread.currentThread());
                        entered.countDown();
                        waitFor(release);
                        return 1;
                    }
                );
                try {
                    waitFor(entered);
                    var second = executor.submit(token -> 2);
                    assertEquals(TaskState.QUEUED, second.state());
                    assertEquals(1, executor.snapshot().active());
                    assertEquals(1, executor.snapshot().queued());
                    assertThrows(
                        RejectedExecutionException.class,
                        () -> executor.submit(token -> 3)
                    );
                    assertEquals(1, executor.snapshot().rejected());
                    release.countDown();
                    assertEquals(1, first.await(WAIT).orThrow());
                    assertEquals(2, second.await(WAIT).orThrow());
                    assertEquals(3, executor.submit(token -> 3).await(WAIT).orThrow());
                    verifyAccounting(executor.snapshot());
                } finally {
                    release.countDown();
                }
            }
        }
    }

    @Test
    void cancelledRunningTaskRetainsCapacityUntilActualExit() throws Exception {
        for (var kind : TaskExecutor.Kind.values()) {
            var limits = new TaskLimits(1, 1, WAIT);
            var executor = kind == TaskExecutor.Kind.IO
                ? TaskExecutor.io("io", limits)
                : TaskExecutor.cpu("cpu", limits);
            try (executor) {
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var first = executor.submit(
                    token -> {
                        entered.countDown();
                        ignoreInterruptUntil(release);
                        assertTrue(token.isCancellationRequested());
                        return 99; // cancellation still wins
                    }
                );
                try {
                    waitFor(entered);
                    assertTrue(first.cancel());
                    assertFalse(first.cancel());
                    assertEquals(TaskState.CANCELLING, first.state());
                    assertTrue(first.resultNow().isEmpty());
                    assertThrows(TimeoutException.class, () -> first.await(Duration.ZERO));
                    assertEquals(1, executor.snapshot().outstanding());
                    assertThrows(
                        RejectedExecutionException.class,
                        () -> executor.submit(token -> 42)
                    );
                    release.countDown();
                    var outcome = assertInstanceOf(TaskResult.Cancelled.class, first.await(WAIT));
                    assertEquals(CancellationReason.REQUESTED, outcome.reason());
                    assertEquals(
                        42,
                        executor.submit(
                            token -> {
                                assertFalse(Thread.currentThread().isInterrupted());
                                return 42;
                            }
                        )
                            .await(WAIT)
                            .orThrow()
                    );
                    verifyAccounting(executor.snapshot());
                } finally {
                    release.countDown();
                }
            }
        }
    }

    @Test
    void queuedCancellationImmediatelyReleasesCapacityAndNeverInvokesBody() throws Exception {
        try (var executor = io(1, 2)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var first = executor.submit(
                token -> {
                    entered.countDown();
                    waitFor(release);
                    return "first";
                }
            );
            try {
                waitFor(entered);
                var cancelled = executor.submit(
                    token -> {
                        fail("Cancelled queued body ran");
                        return "bad";
                    }
                );
                assertTrue(cancelled.cancel());
                assertInstanceOf(TaskResult.Cancelled.class, cancelled.await(WAIT));
                assertEquals(TaskState.CANCELLED, cancelled.state());
                assertEquals(0, executor.snapshot().queued());
                var next = executor.submit(token -> "next");
                release.countDown();
                assertEquals("first", first.await(WAIT).orThrow());
                assertEquals("next", next.await(WAIT).orThrow());
                verifyAccounting(executor.snapshot());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void failurePreservesOriginalCauseAndDoesNotStopExecutor() throws Exception {
        try (var executor = io(1, 1)) {
            var cause = new IOException("test");
            var handle = executor.submit(
                token -> {
                    throw cause;
                }
            );
            var result = assertInstanceOf(TaskResult.Failure.class, handle.await(WAIT));
            assertSame(cause, result.cause());
            assertSame(cause, assertThrows(CompletionException.class, result::orThrow).getCause());
            assertEquals(TaskState.FAILED, handle.state());
            assertFalse(handle.cancel());
            assertEquals(17, executor.submit(token -> 17).await(WAIT).orThrow());
            verifyAccounting(executor.snapshot());
        }
    }

    @Test
    void cancellationPreservesCauseWhileRequestedFirst() throws Exception {
        try (var executor = io(1, 1)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var original = new IOException("cleanup failed");
            var handle = executor.submit(
                token -> {
                    entered.countDown();
                    ignoreInterruptUntil(release);
                    throw original;
                }
            );
            try {
                waitFor(entered);
                assertTrue(handle.cancel());
                executor.shutdown();
                release.countDown();
                var result = assertInstanceOf(TaskResult.Cancelled.class, handle.await(WAIT));
                assertSame(original, result.cause());
                assertEquals(CancellationReason.REQUESTED, result.reason());
                assertSame(
                    original,
                    assertThrows(CancellationException.class, result::orThrow).getCause()
                );
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void callersCannotCompleteInternalResultAndCallbacksCanSubmit() throws Exception {
        try (var executor = io(1, 1)) {
            var release = new CountDownLatch(1);
            var task = executor.submit(
                token -> {
                    waitFor(release);
                    return "actual";
                }
            );
            try {
                var copy = task.result().toCompletableFuture();
                assertTrue(copy.complete(new TaskResult.Success<>("fake")));
                assertTrue(task.resultNow().isEmpty());
                var next = task.result()
                    .thenCompose(
                        result -> executor.submit(token -> result.orThrow() + "!")
                            .result()
                    );
                release.countDown();
                assertEquals(
                    "actual!",
                    next.toCompletableFuture().get(5, TimeUnit.SECONDS).orThrow()
                );
                assertEquals("fake", copy.join().orThrow());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void scopesAreIndependentEvenWithSameDiagnosticOwner() throws Exception {
        try (var executor = io(1, 4);
            var one = executor.openScope(OWNER);
            var two = executor.openScope(OWNER)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var running = executor.submit(
                token -> {
                    entered.countDown();
                    waitFor(release);
                    return "external";
                }
            );
            try {
                waitFor(entered);
                var cancelled = one.submit(token -> "not executed");
                var unaffected = two.submit(token -> "other");
                one.close();
                assertTrue(one.isClosed());
                assertFalse(two.isClosed());
                assertEquals(
                    CancellationReason.SCOPE_SHUTDOWN,
                    assertInstanceOf(TaskResult.Cancelled.class, cancelled.await(WAIT))
                        .reason()
                );
                assertThrows(RejectedExecutionException.class, () -> one.submit(token -> 1));
                release.countDown();
                assertEquals("external", running.await(WAIT).orThrow());
                assertEquals("other", unaffected.await(WAIT).orThrow());
                assertTrue(two.awaitIdle(WAIT));
                assertEquals(0, one.outstanding());
                verifyAccounting(executor.snapshot());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void shutdownSealsAdmissionCancelsAllAndIsIdempotent() throws Exception {
        try (var executor = io(1, 3);
            var scope = executor.openScope(OWNER)) {
            var entered = new CountDownLatch(1);
            var hold = new CountDownLatch(1);
            var running = scope.submit(
                token -> {
                    entered.countDown();
                    hold.await();
                    return 1;
                }
            );
            try {
                waitFor(entered);
                var queued = executor.submit(
                    token -> {
                        fail("queued body ran");
                        return 2;
                    }
                );
                executor.shutdown();
                executor.shutdown();
                assertTrue(scope.isClosed());
                assertThrows(RejectedExecutionException.class, () -> executor.openScope(OWNER));
                assertThrows(RejectedExecutionException.class, () -> executor.execute(() -> {}));
                assertEquals(
                    CancellationReason.EXECUTOR_SHUTDOWN,
                    assertInstanceOf(TaskResult.Cancelled.class, running.await(WAIT)).reason()
                );
                assertEquals(
                    CancellationReason.EXECUTOR_SHUTDOWN,
                    assertInstanceOf(TaskResult.Cancelled.class, queued.await(WAIT)).reason()
                );
                assertTrue(executor.awaitTermination(WAIT));
                assertTrue(executor.snapshot().terminated());
                verifyAccounting(executor.snapshot());
            } finally {
                hold.countDown();
            }
        }
    }

    @Test
    void closeReportsTimeoutInsteadOfPretendingUncooperativeTaskStopped() throws Exception {
        var executor = TaskExecutor.io("slow", new TaskLimits(1, 1, Duration.ofMillis(30)));
        var scope = executor.openScope(OWNER);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var handle = scope.submit(
            token -> {
                entered.countDown();
                ignoreInterruptUntil(release);
                return 7;
            }
        );
        try {
            waitFor(entered);
            assertThrows(TaskShutdownException.class, scope::close);
            assertThrows(TaskShutdownException.class, executor::close);
            assertEquals(1, scope.outstanding());
            assertFalse(executor.snapshot().terminated());
            assertEquals(TaskState.CANCELLING, handle.state());
        } finally {
            release.countDown();
        }
        assertInstanceOf(TaskResult.Cancelled.class, handle.await(WAIT));
        assertTrue(executor.awaitTermination(WAIT));
        scope.close();
        executor.close();
    }

    @Test
    void workerCannotWaitForUnfinishedWorkOrCloseOwnExecutor() throws Exception {
        try (var executor = io(1, 3);
            var scope = executor.openScope(OWNER)) {
            var handle = scope.submit(
                token -> {
                    var next = scope.submit(other -> 12);
                    assertThrows(IllegalStateException.class, () -> next.await(WAIT));
                    assertThrows(IllegalStateException.class, executor::close);
                    assertThrows(IllegalStateException.class, scope::close);
                    assertFalse(scope.isClosed());
                    return next;
                }
            );
            assertEquals(12, handle.await(WAIT).orThrow().await(WAIT).orThrow());
        }
    }

    @Test
    void interruptedWaitDoesNotCancelTaskAndInterruptedCloseRestoresFlag() throws Exception {
        try (var executor = io(1, 1)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var handle = executor.submit(
                token -> {
                    entered.countDown();
                    ignoreInterruptUntil(release);
                    return 5;
                }
            );
            try {
                waitFor(entered);
                Thread.currentThread().interrupt();
                assertThrows(InterruptedException.class, () -> handle.await(WAIT));
                assertFalse(handle.cancellation().isCancellationRequested());
                Thread.currentThread().interrupt();
                assertThrows(TaskShutdownException.class, executor::close);
                assertTrue(Thread.currentThread().isInterrupted());
            } finally {
                Thread.interrupted();
                release.countDown();
            }
            assertInstanceOf(TaskResult.Cancelled.class, handle.await(WAIT));
        }
    }

    @Test
    void concurrentProducersAndCancellationKeepBoundsAndAccounting() throws Exception {
        try (var executor = TaskExecutor.cpu("cpu-stress", new TaskLimits(4, 12, WAIT));
            var producers = Executors.newVirtualThreadPerTaskExecutor()) {
            var running = new AtomicInteger();
            var peak = new AtomicInteger();
            var handles = new ConcurrentLinkedQueue<TaskHandle<Integer>>();
            var calls = new ArrayList<Future<?>>();
            for (int p = 0; p < 8; p++) {
                calls.add(
                    producers.submit(
                        () -> {
                            for (int i = 0; i < 200; i++) {
                                try {
                                    var handle = executor.submit(
                                        token -> {
                                            int count = running.incrementAndGet();
                                            peak.accumulateAndGet(
                                                count,
                                                Math::max
                                            );
                                            try {
                                                token.checkpoint();
                                                return 1;
                                            } finally {
                                                running.decrementAndGet();
                                            }
                                        }
                                    );
                                    handles.add(handle);
                                    if ((i & 1) == 0) {
                                        handle.cancel();
                                    }
                                } catch (RejectedExecutionException expected) {
                                    Thread.yield();
                                }
                                verifyAccounting(executor.snapshot());
                            }
                        }
                    )
                );
            }
            for (var call : calls) {
                call.get(5, TimeUnit.SECONDS);
            }
            for (var handle : handles) {
                assertFalse(handle.await(WAIT) instanceof TaskResult.Failure<?>);
            }
            assertFalse(handles.isEmpty());
            assertTrue(peak.get() <= 4);
            assertEquals(0, executor.snapshot().outstanding());
            assertEquals(handles.size(), executor.snapshot().accepted());
            verifyAccounting(executor.snapshot());
        }
    }

    @Test
    void racingShutdownAndAdmissionNeverLeavesAcceptedTaskUnresolved() throws Exception {
        try (var executor = io(2, 16);
            var producers = Executors.newVirtualThreadPerTaskExecutor()) {
            var handles = new ConcurrentLinkedQueue<TaskHandle<Integer>>();
            handles.add(
                executor.submit(
                    token -> {
                        Thread.sleep(Duration.ofSeconds(5));
                        return 1;
                    }
                )
            );
            var ready = new CountDownLatch(4);
            var start = new CountDownLatch(1);
            var calls = new ArrayList<Future<?>>();
            for (int i = 0; i < 4; i++) {
                calls.add(
                    producers.submit(
                        () -> {
                            ready.countDown();
                            waitFor(start);
                            for (int n = 0; n < 100; n++) {
                                try {
                                    handles.add(executor.submit(token -> 1));
                                } catch (RejectedExecutionException ignored) {
                                    break;
                                }
                            }
                            return null;
                        }
                    )
                );
            }
            waitFor(ready);
            start.countDown();
            executor.shutdown();
            for (var call : calls) {
                call.get(5, TimeUnit.SECONDS);
            }
            assertTrue(executor.awaitTermination(WAIT));
            for (var handle : handles) {
                assertNotNull(handle.await(WAIT));
            }
            verifyAccounting(executor.snapshot());
            assertEquals(handles.size(), executor.snapshot().accepted());
        }
    }

    @Test
    void limiterPermitsAreIdempotentAndCannotOverRelease() {
        var limiter = new TaskLimiter(1);
        var permit = limiter.tryAcquire().orElseThrow();
        assertTrue(limiter.tryAcquire().isEmpty());
        permit.close();
        permit.close();
        assertEquals(1, limiter.available());
        try (var next = limiter.tryAcquire().orElseThrow()) {
            assertEquals(0, limiter.available());
        }
        assertEquals(1, limiter.available());
    }

    @Test
    void validatesLimitsAndDurations() {
        assertThrows(IllegalArgumentException.class, () -> TaskLimits.of(0, 1));
        assertThrows(IllegalArgumentException.class, () -> TaskLimits.of(3, 2));
        assertThrows(IllegalArgumentException.class, () -> new TaskLimits(1, 1, Duration.ZERO));
        assertThrows(
            IllegalArgumentException.class,
            () -> new TaskLimits(1, 1, Duration.ofSeconds(Long.MAX_VALUE))
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> TaskExecutor.io(" ", TaskLimits.of(1, 1))
        );
        assertThrows(IllegalArgumentException.class, () -> new TaskLimiter(0));
    }
}
