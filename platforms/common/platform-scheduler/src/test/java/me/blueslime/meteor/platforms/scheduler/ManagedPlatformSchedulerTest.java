package me.blueslime.meteor.platforms.scheduler;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ManagedPlatformSchedulerTest {
    static final NamespacedKey OWNER = NamespacedKey.parse("test:owner");
    static final ExecutionTarget G = ExecutionTarget.global();
    static final ExecutionTarget A = ExecutionTarget.async();

    static class Fake implements SchedulerDispatch {
        record Pending(
            ExecutionTarget target,
            ScheduleDelay delay,
            Runnable run,
            Consumer<Throwable> reject,
            AtomicBoolean cancelled
        ) {}

        final List<Pending> pending = new CopyOnWriteArrayList<>();
        final ThreadLocal<ExecutionTarget> local = new ThreadLocal<>();
        final AtomicInteger closes = new AtomicInteger();

        @Override
        public boolean supports(ExecutionTarget t, ScheduleDelay d) {
            return t.kind() != ExecutionTarget.Kind.ASYNC;
        }

        @Override
        public boolean isOn(ExecutionTarget t) {
            return t.equals(local.get());
        }

        @Override
        public Ticket dispatch(
            ExecutionTarget t,
            ScheduleDelay d,
            Runnable run,
            Consumer<Throwable> reject
        ) {
            var p = new Pending(t, d, run, reject, new AtomicBoolean());
            pending.add(p);
            return () -> p.cancelled().set(true);
        }

        void complete(int i) {
            var p = pending.get(i);
            local.set(p.target());
            try {
                p.run.run();
            } finally {
                local.remove();
            }
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    static <T> T result(ScheduledTask<T> task) throws Exception {
        return task.result().toCompletableFuture().get(3, TimeUnit.SECONDS);
    }

    @Test
    void exactAffinityAndNoFallback() throws Exception {
        var fake = new Fake();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(8, 4));
            var scope = scheduler.openScope(OWNER)) {
            var target = ExecutionTarget.entity(UUID.randomUUID());
            var task = scope.schedule(
                target,
                ScheduleDelay.ticks(3),
                c -> scheduler.isOn(target) && !scheduler.isOn(G)
            );
            assertEquals(target, fake.pending.getFirst().target());
            assertEquals(ScheduleDelay.ticks(3), fake.pending.getFirst().delay());
            assertThrows(
                UnsupportedOperationException.class,
                () -> scope.execute(A, () -> fail("fallback"))
            );
            fake.complete(0);
            assertTrue(result(task));
            assertEquals(0, scheduler.outstanding());
        }
        assertEquals(1, fake.closes.get());
    }

    @Test
    void perScopeAndGlobalAdmissionBounded() throws Exception {
        var fake = new Fake();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(2, 1));
            var a = scheduler.openScope(OWNER);
            var b = scheduler.openScope(OWNER);
            var c = scheduler.openScope(OWNER)) {
            a.execute(G, () -> {});
            b.execute(G, () -> {});
            assertThrows(RejectedExecutionException.class, () -> a.execute(G, () -> {}));
            assertThrows(RejectedExecutionException.class, () -> c.execute(G, () -> {}));
            fake.complete(0);
            c.execute(G, () -> {});
            assertEquals(2, scheduler.outstanding());
        }
    }

    @Test
    void queuedCancellationRejectsLateNativeCallback() {
        var fake = new Fake();
        var calls = new AtomicInteger();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(4, 4));
            var scope = scheduler.openScope(OWNER)) {
            var task = scope.execute(G, calls::incrementAndGet);
            assertTrue(task.cancel());
            assertFalse(task.cancel());
            fake.complete(0);
            assertEquals(0, calls.get());
            assertEquals(ScheduledTask.State.CANCELLED, task.state());
            assertTrue(fake.pending.getFirst().cancelled.get());
            assertEquals(0, scope.outstanding());
            assertThrows(
                CompletionException.class,
                () -> task.result().toCompletableFuture().join()
            );
        }
    }

    @Test
    void scopeIsolationAndLateRejectionDoesNotOverrideCompletion() throws Exception {
        var fake = new Fake();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(4, 4));
            var a = scheduler.openScope(OWNER);
            var b = scheduler.openScope(OWNER)) {
            var one = a.execute(G, () -> fail("cancelled"));
            var two = b.submit(G, c -> 42);
            a.close();
            assertEquals(ScheduledTask.State.CANCELLED, one.state());
            assertThrows(RejectedExecutionException.class, () -> a.execute(G, () -> {}));
            fake.complete(0);
            fake.complete(1);
            fake.pending.get(1).reject.accept(new IllegalStateException("late"));
            assertEquals(42, result(two));
            assertFalse(b.isClosed());
        }
    }

    @Test
    void retiredEntityCompletesFailureNotGlobal() {
        var fake = new Fake();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(4, 4));
            var scope = scheduler.openScope(OWNER)) {
            var task = scope.execute(
                ExecutionTarget.entity(UUID.randomUUID()),
                () -> fail("retired entity")
            );
            var failure = new IllegalStateException("entity retired");
            fake.pending.getFirst().reject.accept(failure);
            fake.complete(0);
            assertEquals(ScheduledTask.State.FAILED, task.state());
            assertSame(
                failure,
                assertThrows(
                    CompletionException.class,
                    () -> task.result().toCompletableFuture().join()
                )
                    .getCause()
            );
        }
    }

    @Test
    void repeatFixedDelayAndDuplicateCallbacksIgnored() {
        var fake = new Fake();
        var calls = new AtomicInteger();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(4, 4));
            var scope = scheduler.openScope(OWNER)) {
            var task = scope.repeat(
                G,
                ScheduleDelay.immediate(),
                ScheduleDelay.ticks(3),
                calls::incrementAndGet
            );
            fake.complete(0);
            assertEquals(1, calls.get());
            assertEquals(ScheduleDelay.ticks(3), fake.pending.get(1).delay());
            fake.complete(0);
            assertEquals(1, calls.get());
            fake.complete(1);
            assertEquals(2, calls.get());
            assertEquals(1, scope.outstanding());
            scope.close();
            fake.complete(2);
            assertEquals(2, calls.get());
            assertEquals(ScheduledTask.State.CANCELLED, task.state());
        }
    }

    @Test
    void runningCancellationWaitsAndDoesNotInterrupt() throws Exception {
        var fake = new Fake();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var scheduler = new ManagedPlatformScheduler(
            fake,
            new SchedulerLimits(4, 4, Duration.ofMillis(30))
        );
        var scope = scheduler.openScope(OWNER);
        var task = scope.submit(
            G,
            c -> {
                entered.countDown();
                release.await();
                assertFalse(Thread.currentThread().isInterrupted());
                return c.requested();
            }
        );
        var thread = Thread.ofPlatform().start(() -> fake.complete(0));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            scope.shutdown();
            assertEquals(ScheduledTask.State.CANCELLING, task.state());
            assertFalse(task.result().toCompletableFuture().isDone());
            assertThrows(SchedulerShutdownException.class, scheduler::close);
            assertEquals(0, fake.closes.get());
            assertEquals(1, scheduler.outstanding());
        } finally {
            release.countDown();
            thread.join(3000);
            scheduler.close();
        }
        assertEquals(ScheduledTask.State.CANCELLED, task.state());
        assertEquals(1, fake.closes.get());
    }

    @Test
    void inlineDispatchAndSelfJoinAreSafe() throws Exception {
        SchedulerDispatch inline = new SchedulerDispatch() {
            public boolean supports(ExecutionTarget t, ScheduleDelay d) {
                return true;
            }

            public boolean isOn(ExecutionTarget t) {
                return true;
            }

            public Ticket dispatch(
                ExecutionTarget t,
                ScheduleDelay d,
                Runnable work,
                Consumer<Throwable> reject
            ) {
                work.run();
                return () -> {};
            }
        };
        try (var scheduler = new ManagedPlatformScheduler(inline, SchedulerLimits.of(2, 2));
            var scope = scheduler.openScope(OWNER)) {
            var task = scope.submit(
                G,
                c -> {
                    assertThrows(
                        IllegalStateException.class,
                        () -> scope.awaitIdle(Duration.ZERO)
                    );
                    return 8;
                }
            );
            assertEquals(8, result(task));
            assertEquals(0, scheduler.outstanding());
        }
    }

    @Test
    void adapterDispatchRaceCannotCloseUntilTicketReturned() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        var fake = new Fake() {
            @Override
            public Ticket dispatch(
                ExecutionTarget t,
                ScheduleDelay d,
                Runnable run,
                Consumer<Throwable> reject
            ) {
                entered.countDown();
                try {
                    release.await();
                } catch (InterruptedException ex) {
                    throw new AssertionError(ex);
                }
                return () -> cancelled.set(true);
            }
        };
        var scheduler = new ManagedPlatformScheduler(
            fake,
            new SchedulerLimits(4, 4, Duration.ofMillis(30))
        );
        var scope = scheduler.openScope(OWNER);
        var handle = new AtomicReference<ScheduledTask<Void>>();
        var thread = Thread.ofPlatform().start(() -> handle.set(scope.execute(G, () -> fail("late"))));
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            assertThrows(SchedulerShutdownException.class, scheduler::close);
            assertEquals(0, fake.closes.get());
        } finally {
            release.countDown();
            thread.join(3000);
            scheduler.close();
        }
        assertTrue(cancelled.get());
        assertEquals(ScheduledTask.State.CANCELLED, handle.get().state());
    }

    @Test
    void realVirtualThreadAsyncAndDelayedCancellation() throws Exception {
        try (var executor = TaskExecutor.io("platform-test", TaskLimits.of(2, 8));
            var scheduler = new ManagedPlatformScheduler(
                new CoreAsyncDispatch(executor, OWNER),
                SchedulerLimits.of(8, 8)
            );
            var scope = scheduler.openScope(OWNER)) {
            var task = scope.submit(
                A,
                c -> Thread.currentThread().isVirtual()
                    && scheduler.isOn(A)
                    && !scheduler.isOn(G)
            );
            assertTrue(result(task));
            var delayed = scope.schedule(
                A,
                ScheduleDelay.wallTime(Duration.ofDays(1)),
                c -> {
                    fail("cancelled");
                    return null;
                }
            );
            assertTrue(delayed.cancel());
            assertThrows(
                UnsupportedOperationException.class,
                () -> scope.schedule(A, ScheduleDelay.ticks(1), c -> true)
            );
        }
    }

    @Test
    void dispatchRejectionAndBodyFailureObservable() {
        var fake = new Fake();
        try (var scheduler = new ManagedPlatformScheduler(fake, SchedulerLimits.of(4, 4));
            var scope = scheduler.openScope(OWNER)) {
            var bad = scope.submit(
                G,
                c -> {
                    throw new IllegalArgumentException("body");
                }
            );
            fake.complete(0);
            assertEquals(
                "body",
                assertThrows(
                    CompletionException.class,
                    () -> bad.result().toCompletableFuture().join()
                )
                    .getCause()
                    .getMessage()
            );
            assertEquals(0, scope.outstanding());
        }
    }

    @Test
    void routingDoesNotCloseSameAdapterTwice() {
        var fake = new Fake();
        var router = new RoutingSchedulerDispatch(
            Map.of(
                ExecutionTarget.Kind.GLOBAL,
                fake,
                ExecutionTarget.Kind.ENTITY,
                fake
            )
        );
        assertFalse(router.supports(A, ScheduleDelay.immediate()));
        router.close();
        router.close();
        assertEquals(1, fake.closes.get());
    }
}
