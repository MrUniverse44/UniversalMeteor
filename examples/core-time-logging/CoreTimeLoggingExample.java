import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.*;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.core.logging.*;
import me.blueslime.meteor.core.time.*;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Exercises successive activation scopes, not actual JAR loading or class unloading. */
public final class CoreTimeLoggingExample {
    static final NamespacedKey STATUS = NamespacedKey.parse("demo:status");
    static final NamespacedKey ROOT = NamespacedKey.parse("demo:meteor");
    static final MeteorIdentity IDENTITY = MeteorIdentity.of("demo:meteor", "4.0.0-SNAPSHOT");

    record Refresh(
        int generation
    ) implements Event {}

    static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
    }

    static final class Capture implements LogSink {
        final ConcurrentLinkedQueue<LogEntry> entries = new ConcurrentLinkedQueue<>();

        public boolean isEnabled(LogLevel level) {
            return level != LogLevel.DEBUG;
        }

        public void write(LogEntry entry) {
            entries.add(entry);
        }
    }

    static final class Status implements Lifecycle {
        final int generation;
        final boolean fail;
        final ServiceContainer registry;
        final AtomicInteger refreshes = new AtomicInteger();
        final CountDownLatch entered = new CountDownLatch(1);
        TimerScope scope;
        TimerHandle delayed, repeating;
        Subscription subscription;

        Status(ServiceContainer registry, int generation, boolean fail) {
            this.registry = registry;
            this.generation = generation;
            this.fail = fail;
        }

        @Override
        public void start(LifecycleContext context) throws Exception {
            var timer = registry.require(TimerScheduler.class);
            var bus = registry.require(EventBus.class);
            var logger = registry.require(MeteorLogger.class)
                .child("status")
                .with("generation", generation);
            scope = context.own("activation timers", timer.openScope(STATUS));
            subscription = context.own(
                "status subscription",
                bus.subscribe(
                    Refresh.class,
                    STATUS,
                    event -> {
                        check(
                            event.generation() == generation,
                            "A stale listener was called"
                        );
                        check(
                            Thread.currentThread().isVirtual(),
                            "Timer user code must execute on a virtual thread"
                        );
                        refreshes.incrementAndGet();
                        logger.info("Refreshed");
                    }
                )
            );
            delayed = scope.schedule(
                Duration.ofHours(1),
                () -> {
                    throw new AssertionError("Old timer fired");
                }
            );
            repeating = scope.repeat(
                Duration.ZERO,
                Duration.ofMillis(10),
                RepeatMode.FIXED_DELAY,
                token -> {
                    bus.publish(new Refresh(generation)).orThrow();
                    entered.countDown();
                    new CountDownLatch(1).await();
                    return null;
                }
            );
            check(entered.await(5, TimeUnit.SECONDS), "Timer did not start");
            if (fail) {
                throw new IOException("Simulated failed extension activation");
            }
        }
    }

    static void runActivation(ServiceContainer registry, int generation, boolean fail) {
        var status = new Status(registry, generation, fail);
        try (var coordinator = LifecycleCoordinator.builder(IDENTITY).add(STATUS, status).build()) {
            if (fail) {
                try {
                    coordinator.start();
                    throw new AssertionError("Expected rollback");
                } catch (LifecycleException ex) {
                    check(ex.getCause() instanceof IOException, "Startup error lost");
                    check(ex.failures().size() == 1, "Unexpected cleanup failure");
                }
            } else {
                coordinator.start();
                coordinator.stop();
            }
            check(status.scope.isClosed() && status.scope.outstanding() == 0, "Scope leaked");
            check(
                status.delayed.snapshot().state() == TimerState.CANCELLED,
                "Delayed registration leaked"
            );
            check(
                status.repeating.snapshot().state() == TimerState.CANCELLED,
                "Running timer leaked"
            );
            check(status.repeating.snapshot().acceptedExecutions() == 1, "Unexpected repeat");
            check(!status.subscription.isActive(), "Subscription leaked");
            check(status.refreshes.get() == 1, "Unexpected refresh");
        }
    }

    public static void main(String[] args) throws Exception {
        var capture = new Capture();
        try (var registry = new ServiceContainer();
            var executor = TaskExecutor.io("example", TaskLimits.of(2, 8));
            var bus = new EventBus();
            var scheduler = new TimerScheduler("example", executor, TimerLimits.of(8))) {
            try (var timers = registry.register(TimerScheduler.class, scheduler);
                var events = registry.register(EventBus.class, bus);
                var logs = registry.register(
                    MeteorLogger.class,
                    new MeteorLogger(ROOT, capture)
                )) {
                registry.require(MeteorLogger.class)
                    .debug(
                        () -> {
                            throw new AssertionError("Disabled log evaluated");
                        }
                    );
                // Independent lifecycle generations with the same logical owner.
                runActivation(registry, 1, false);
                runActivation(registry, 2, true);
                runActivation(registry, 3, false);
                check(
                    scheduler.outstanding() == 0 && scheduler.queuedControlTasks() == 0,
                    "Timers leaked"
                );
                check(bus.subscriptionCount() == 0, "Listeners leaked");
                check(executor.snapshot().outstanding() == 0, "Worker jobs leaked");
                check(
                    capture.entries.stream()
                        .map(e -> e.context().fields().get("generation"))
                        .toList()
                        .equals(List.of("1", "2", "3")),
                    "Log context leaked between activations"
                );
            }
            check(registry.find(TimerScheduler.class).isEmpty(), "Service registration leaked");
            scheduler.close();
            check(scheduler.isTerminated(), "Timer control thread leaked");
            check(
                executor.submit(token -> 25).await(Duration.ofSeconds(5)).orThrow() == 25,
                "Closing scheduler closed borrowed executor"
            );
        }
        System.out.println(
            "Core Time/Logging: activation 1, failed activation 2 rollback, activation 3, shared runtime cleanup: OK"
        );
    }
}
