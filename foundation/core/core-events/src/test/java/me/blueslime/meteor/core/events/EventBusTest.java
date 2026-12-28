package me.blueslime.meteor.core.events;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class EventBusTest {
    private static final NamespacedKey PLAYERS = NamespacedKey.parse("demo:players");
    private static final NamespacedKey STATUS = NamespacedKey.parse("demo:status");
    private static final Duration WAIT = Duration.ofSeconds(5);

    interface PlayerEvent extends Event {}

    record Joined(
        String name
    ) implements PlayerEvent, AsyncEvent {}

    record Other() implements Event {}

    static final class Mutable implements CancellableEvent {
        private boolean cancelled;

        @Override
        public boolean isCancelled() {
            return cancelled;
        }

        @Override
        public void setCancelled(boolean cancelled) {
            this.cancelled = cancelled;
        }
    }

    static final class InvalidAsync implements CancellableEvent, AsyncEvent {
        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public void setCancelled(boolean cancelled) {}
    }

    private static SubscriptionOptions opts(
        NamespacedKey owner,
        EventPriority priority,
        boolean receiveCancelled
    ) {
        return new SubscriptionOptions(owner, priority, receiveCancelled);
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS), "Timed out waiting for latch");
    }

    private static TaskExecutor executor(int max) {
        return TaskExecutor.io("events-test", new TaskLimits(1, max, WAIT));
    }

    @Test
    void priorityAndRegistrationOrderWithPolymorphicRoutingOnCallerThread() {
        try (var bus = new EventBus()) {
            var seen = new ArrayList<String>();
            var caller = Thread.currentThread();
            bus.subscribe(
                Joined.class,
                opts(PLAYERS, EventPriority.LOW, false),
                e -> seen.add("low")
            );
            bus.subscribe(
                Event.class,
                opts(PLAYERS, EventPriority.NORMAL, false),
                e -> seen.add("any")
            );
            bus.subscribe(
                PlayerEvent.class,
                opts(STATUS, EventPriority.HIGH, false),
                e -> {
                    assertSame(caller, Thread.currentThread());
                    seen.add("parent");
                }
            );
            bus.subscribe(Joined.class, PLAYERS, e -> seen.add(e.name()));
            bus.subscribe(Other.class, PLAYERS, e -> fail("Wrong type dispatched"));
            var report = bus.publish(new Joined("Justin"));
            assertEquals(List.of("parent", "any", "Justin", "low"), seen);
            assertEquals(4, report.matched());
            assertEquals(4, report.invoked());
            assertEquals(4, report.succeeded());
            assertSame(report, report.orThrow());
        }
    }

    @Test
    void cancellationCanBeObservedAndReversedByOptedInListeners() {
        try (var bus = new EventBus()) {
            var seen = new ArrayList<String>();
            bus.subscribe(
                Mutable.class,
                opts(PLAYERS, EventPriority.HIGHEST, false),
                e -> {
                    seen.add("cancel");
                    e.cancel();
                }
            );
            bus.subscribe(
                Mutable.class,
                opts(PLAYERS, EventPriority.HIGH, false),
                e -> fail("Cancelled event leaked")
            );
            bus.subscribe(
                Mutable.class,
                opts(STATUS, EventPriority.NORMAL, true),
                e -> {
                    assertTrue(e.isCancelled());
                    seen.add("restore");
                    e.setCancelled(false);
                }
            );
            bus.subscribe(
                Mutable.class,
                opts(STATUS, EventPriority.LOW, false),
                e -> seen.add("last")
            );
            var event = new Mutable();
            var result = bus.publish(event);
            assertEquals(List.of("cancel", "restore", "last"), seen);
            assertFalse(event.isCancelled());
            assertEquals(1, result.skippedCancelled());
            assertEquals(3, result.invoked());
            assertTrue(result.successful());
        }
    }

    @Test
    void failuresAreExplicitUnderBothPoliciesAndHandlerFailureIsPreserved() {
        var cause = new IOException("listener");
        var secondary = new IllegalStateException("handler");
        var errors = new ArrayList<EventFailure>();
        try (var bus = new EventBus(
            failure -> {
                errors.add(failure);
                throw secondary;
            }
        )) {
            var called = new AtomicInteger();
            var subscription = bus.subscribe(
                Joined.class,
                PLAYERS,
                e -> {
                    throw cause;
                }
            );
            bus.subscribe(Joined.class, STATUS, e -> called.incrementAndGet());
            var continued = bus.publish(new Joined("a"));
            assertEquals(1, called.get());
            assertEquals(2, continued.invoked());
            assertEquals(1, continued.succeeded());
            assertEquals(1, errors.size());
            var failure = continued.failures().getFirst();
            assertEquals(subscription.id(), failure.subscriptionId());
            assertEquals(PLAYERS, failure.owner());
            assertSame(cause, failure.cause());
            assertSame(secondary, failure.handlerFailure());
            assertEquals(DispatchReport.StopReason.COMPLETED, continued.stopReason());
            var thrown = assertThrows(EventDispatchException.class, continued::orThrow);
            assertSame(continued, thrown.report());
            assertSame(cause, thrown.getCause());
            assertArrayEquals(new Throwable[] { secondary }, thrown.getSuppressed());
            assertEquals(0, cause.getSuppressed().length);
            assertThrows(UnsupportedOperationException.class, () -> continued.failures().clear());

            var stopped = bus.publish(new Joined("b"), DispatchPolicy.FAIL_FAST);
            assertEquals(DispatchReport.StopReason.FAIL_FAST, stopped.stopReason());
            assertEquals(1, stopped.notVisited());
            assertEquals(1, called.get());
            assertFalse(stopped.successful());
        }
    }

    @Test
    void subscriptionAndOwnerRemovalInvalidateCachedRoutesWithoutAffectingOtherOwners() {
        try (var bus = new EventBus()) {
            var log = new ArrayList<String>();
            var first = bus.subscribe(Joined.class, PLAYERS, e -> log.add("one"));
            var second = bus.subscribe(Joined.class, PLAYERS, e -> log.add("two"));
            var other = bus.subscribe(PlayerEvent.class, STATUS, e -> log.add("other"));
            bus.publish(new Joined("warm cache"));
            log.clear();
            first.close();
            first.close();
            assertEquals(1, bus.unsubscribeOwner(PLAYERS));
            assertEquals(0, bus.unsubscribeOwner(PLAYERS));
            assertFalse(second.isActive());
            assertTrue(other.isActive());
            assertEquals(1, bus.subscriptionCount());
            var newOne = bus.subscribe(Joined.class, PLAYERS, e -> log.add("new"));
            second.close(); // stale handle cannot remove a replacement
            assertTrue(newOne.isActive());
            assertEquals(2, bus.publish(new Joined("after change")).succeeded());
            assertEquals(List.of("other", "new"), log);
        }
    }

    @Test
    void reentrantDispatchAndSubscriptionMutationUseStableSnapshot() {
        try (var bus = new EventBus()) {
            var log = new ArrayList<String>();
            bus.subscribe(Other.class, STATUS, e -> log.add("nested"));
            bus.subscribe(
                Joined.class,
                opts(STATUS, EventPriority.HIGH, false),
                e -> {
                    log.add("first");
                    bus.unsubscribeOwner(PLAYERS);
                    bus.subscribe(Joined.class, PLAYERS, late -> log.add("late"));
                    bus.publish(new Other());
                }
            );
            bus.subscribe(Joined.class, PLAYERS, e -> fail("Removed callback ran"));
            var report = bus.publish(new Joined("root"));
            assertEquals(List.of("first", "nested"), log);
            assertEquals(1, report.skippedInactive());
            assertEquals(1, report.invoked());
            assertEquals(1, bus.publish(new Other()).matched());
        }
    }

    @Test
    void asyncDispatchRunsOnceOnScopedVirtualThreadPreservingPerEventOrder() throws Exception {
        try (var executor = executor(4);
            var scope = executor.openScope(STATUS);
            var bus = new EventBus()) {
            var log = new ArrayList<String>();
            Thread caller = Thread.currentThread();
            bus.subscribe(
                Joined.class,
                opts(STATUS, EventPriority.HIGH, false),
                e -> {
                    assertNotSame(caller, Thread.currentThread());
                    assertTrue(Thread.currentThread().isVirtual());
                    log.add("high");
                }
            );
            bus.subscribe(Joined.class, PLAYERS, e -> log.add("normal"));
            var task = bus.publishAsync(new Joined("async"), scope, DispatchPolicy.FAIL_FAST);
            assertTrue(task.await(WAIT).orThrow().successful());
            assertEquals(List.of("high", "normal"), log);
            assertThrows(
                IllegalArgumentException.class,
                () -> bus.publishAsync(new InvalidAsync(), scope)
            );
        }
    }

    @Test
    void asyncCapturesSnapshotAtSubmissionAndSkipsDetachedListeners() throws Exception {
        try (var executor = executor(3);
            var scope = executor.openScope(STATUS);
            var bus = new EventBus()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var block = executor.submit(
                token -> {
                    entered.countDown();
                    await(release);
                    return null;
                }
            );
            try {
                await(entered);
                var seen = new ArrayList<String>();
                var stale = bus.subscribe(
                    Joined.class,
                    PLAYERS,
                    e -> fail("Detached async listener ran")
                );
                bus.subscribe(Joined.class, STATUS, e -> seen.add("kept"));
                var pending = bus.publishAsync(new Joined("queued"), scope);
                stale.close();
                bus.subscribe(Joined.class, PLAYERS, e -> fail("Late subscriber saw queued event"));
                release.countDown();
                block.await(WAIT).orThrow();
                var report = pending.await(WAIT).orThrow();
                assertEquals(List.of("kept"), seen);
                assertEquals(2, report.matched());
                assertEquals(1, report.skippedInactive());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void asyncRejectionAndScopedCancellationAreVisible() throws Exception {
        try (var executor = executor(2);
            var scope = executor.openScope(STATUS);
            var bus = new EventBus()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var block = executor.submit(
                token -> {
                    entered.countDown();
                    await(release);
                    return null;
                }
            );
            try {
                await(entered);
                bus.subscribe(Joined.class, PLAYERS, e -> fail("Cancelled event ran"));
                var pending = bus.publishAsync(new Joined("cancel"), scope);
                assertThrows(
                    RejectedExecutionException.class,
                    () -> bus.publishAsync(new Joined("excess"), scope)
                );
                scope.close();
                assertEquals(
                    CancellationReason.SCOPE_SHUTDOWN,
                    assertInstanceOf(TaskResult.Cancelled.class, pending.await(WAIT)).reason()
                );
                release.countDown();
                block.await(WAIT).orThrow();
                assertThrows(
                    RejectedExecutionException.class,
                    () -> bus.publishAsync(new Joined("closed"), scope)
                );
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void cancellationBetweenAsyncCallbacksPreventsFurtherListeners() throws Exception {
        try (var executor = executor(2);
            var scope = executor.openScope(STATUS);
            var bus = new EventBus()) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var late = new AtomicInteger();
            bus.subscribe(
                Joined.class,
                opts(STATUS, EventPriority.HIGH, false),
                e -> {
                    entered.countDown();
                    release.await();
                }
            );
            bus.subscribe(Joined.class, PLAYERS, e -> late.incrementAndGet());
            var task = bus.publishAsync(new Joined("active"), scope);
            try {
                await(entered);
                assertTrue(task.cancel());
                assertInstanceOf(TaskResult.Cancelled.class, task.await(WAIT));
                assertEquals(0, late.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void closeDetachesAndSealsButNeverOwnsExternalExecutor() throws Exception {
        try (var executor = executor(2);
            var scope = executor.openScope(STATUS);
            var bus = new EventBus()) {
            var subscription = bus.subscribe(Joined.class, PLAYERS, e -> {});
            bus.close();
            bus.close();
            assertFalse(subscription.isActive());
            assertEquals(0, bus.subscriptionCount());
            assertTrue(bus.isClosed());
            assertThrows(
                IllegalStateException.class,
                () -> bus.subscribe(Joined.class, PLAYERS, e -> {})
            );
            assertThrows(IllegalStateException.class, () -> bus.publish(new Joined("closed")));
            assertThrows(
                IllegalStateException.class,
                () -> bus.publishAsync(new Joined("closed"), scope)
            );
            assertEquals(3, scope.submit(token -> 3).await(WAIT).orThrow());
        }
    }

    @Test
    void interruptionIsPreservedAndStopsRemainingListeners() {
        try (var bus = new EventBus()) {
            bus.subscribe(
                Joined.class,
                PLAYERS,
                e -> {
                    throw new InterruptedException("stop");
                }
            );
            bus.subscribe(Joined.class, STATUS, e -> fail("Interrupted dispatch continued"));
            try {
                var report = bus.publish(new Joined("interrupt"));
                assertTrue(Thread.currentThread().isInterrupted());
                assertEquals(DispatchReport.StopReason.INTERRUPTED, report.stopReason());
                assertEquals(1, report.notVisited());
                assertInstanceOf(InterruptedException.class, report.failures().getFirst().cause());
            } finally {
                Thread.interrupted();
            }
        }
    }

    @Test
    void errorIsNotTreatedAsRecoverableListenerException() {
        try (var bus = new EventBus()) {
            var cause = new AssertionError("fatal");
            bus.subscribe(
                Joined.class,
                PLAYERS,
                e -> {
                    throw cause;
                }
            );
            bus.subscribe(Joined.class, STATUS, e -> fail("Error propagation failed"));
            assertSame(
                cause,
                assertThrows(AssertionError.class, () -> bus.publish(new Joined("fatal")))
            );
        }
    }

    @Test
    void concurrentPublicationsAndMutationsHaveNoDuplicateOrLostStableListeners() throws Exception {
        try (var bus = new EventBus();
            var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var stable = new AtomicInteger();
            bus.subscribe(Joined.class, STATUS, e -> stable.incrementAndGet());
            var workers = new ArrayList<Future<?>>();
            for (int n = 0; n < 4; n++) {
                workers.add(
                    pool.submit(
                        () -> {
                            for (int i = 0; i < 100; i++) {
                                var report = bus.publish(new Joined("parallel"));
                                assertTrue(report.successful());
                                assertEquals(
                                    report.matched(),
                                    report.invoked() + report.skippedInactive()
                                );
                            }
                        }
                    )
                );
            }
            workers.add(
                pool.submit(
                    () -> {
                        for (int i = 0; i < 100; i++) {
                            try (var temporary = bus.subscribe(Joined.class, PLAYERS, e -> {})) {
                                if ((i & 1) == 0) {
                                    bus.unsubscribeOwner(PLAYERS);
                                }
                            }
                        }
                    }
                )
            );
            for (var worker : workers) {
                worker.get(5, TimeUnit.SECONDS);
            }
            assertEquals(400, stable.get());
            assertEquals(1, bus.subscriptionCount());
        }
    }
}
