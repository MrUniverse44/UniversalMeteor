import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.core.api.MeteorIdentity;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.*;
import me.blueslime.meteor.core.lifecycle.*;

import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** JAR-only integration, no native Minecraft API or database. */
public final class CoreRuntimeExample {
    record PlayerJoined(
        String name
    ) implements Event {}

    record RefreshRequested() implements AsyncEvent {}

    private static final NamespacedKey EXECUTION = NamespacedKey.parse("demo:execution");
    private static final NamespacedKey EVENTS = NamespacedKey.parse("demo:events");
    private static final NamespacedKey STATUS = NamespacedKey.parse("demo:status");

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    static final class StatusComponent implements Lifecycle {
        final ServiceContainer container;
        final boolean fail;
        final AtomicInteger joins = new AtomicInteger();
        final AtomicInteger rootJoins;
        final CountDownLatch refreshStarted = new CountDownLatch(1);
        TaskScope scope;
        Subscription subscription;
        TaskHandle<DispatchReport> refresh;

        StatusComponent(ServiceContainer container, boolean fail, AtomicInteger rootJoins) {
            this.container = container;
            this.fail = fail;
            this.rootJoins = rootJoins;
        }

        @Override
        public void start(LifecycleContext context) throws Exception {
            var executor = container.require(TaskExecutor.class);
            var bus = container.require(EventBus.class);
            scope = context.own("status tasks", executor.openScope(STATUS));
            subscription = context.own(
                "status listener",
                bus.subscribe(
                    PlayerJoined.class,
                    STATUS,
                    event -> joins.incrementAndGet()
                )
            );
            context.own(
                "background refresh",
                bus.subscribe(
                    RefreshRequested.class,
                    STATUS,
                    event -> {
                        check(
                            Thread.currentThread().isVirtual(),
                            "Refresh must run on a virtual thread"
                        );
                        refreshStarted.countDown();
                        // Represents an interruptible I/O wait, not a Minecraft API call.
                        new CountDownLatch(1).await();
                    }
                )
            );
            check(
                bus.publish(new PlayerJoined("Example")).orThrow().succeeded() == 2,
                "Both owners must receive join"
            );
            check(joins.get() == 1 && rootJoins.get() == 1, "Join was not observed");
            refresh = bus.publishAsync(new RefreshRequested(), scope);
            check(refreshStarted.await(5, TimeUnit.SECONDS), "Async refresh never entered");
            if (fail) {
                throw new IOException("simulated status initialization failure");
            }
        }

        @Override
        public void stop(LifecycleContext context) {
            check(
                !container.require(EventBus.class).isClosed(),
                "Bus stopped before dependent component"
            );
        }
    }

    static void run(boolean fail) {
        var rootJoins = new AtomicInteger();
        var identity = MeteorIdentity.of("demo:meteor", "4.0.0-SNAPSHOT");
        try (var registry = new ServiceContainer()) {
            var external = registry.register(String.class, "unrelated");
            var status = new StatusComponent(registry, fail, rootJoins);
            TaskExecutor[] executor = new TaskExecutor[1];
            EventBus[] bus = new EventBus[1];
            try (var lifecycle = LifecycleCoordinator.builder(identity)
                .add(
                    EXECUTION,
                    context -> {
                        executor[0] = context.own(
                            "background executor",
                            TaskExecutor.io(
                                "meteor-core",
                                new TaskLimits(
                                    2,
                                    8,
                                    Duration.ofSeconds(5)
                                )
                            )
                        );
                        context.own(
                            "executor binding",
                            registry.register(TaskExecutor.class, executor[0])
                        );
                    }
                )
                .add(
                    EVENTS,
                    new Lifecycle() {
                        @Override
                        public void start(LifecycleContext context) {
                            bus[0] = context.own("event bus", new EventBus());
                            context.own(
                                "bus binding",
                                registry.register(EventBus.class, bus[0])
                            );
                            context.own(
                                "unrelated event owner",
                                bus[0].subscribe(
                                    PlayerJoined.class,
                                    EVENTS,
                                    event -> rootJoins.incrementAndGet()
                                )
                            );
                        }

                        @Override
                        public void stop(LifecycleContext context)
                            throws Exception {
                            check(
                                status.scope.isClosed()
                                    && status.scope.outstanding() == 0,
                                "Dependent task scope did not drain"
                            );
                            check(
                                !status.subscription.isActive(),
                                "Dependent subscription leaked"
                            );
                            check(
                                status.refresh.await(Duration.ofSeconds(5)) instanceof TaskResult.Cancelled<?>,
                                "Async publication did not cancel"
                            );
                            check(
                                bus[0].publish(new PlayerJoined("After status"))
                                    .orThrow()
                                    .succeeded() == 1,
                                "Other owner was incorrectly removed"
                            );
                            check(
                                rootJoins.get() == 2 && status.joins.get() == 1,
                                "Wrong owner cleanup"
                            );
                        }
                    },
                    EXECUTION
                )
                .add(STATUS, status, EXECUTION, EVENTS)
                .build()) {
                if (fail) {
                    try {
                        lifecycle.start();
                        throw new AssertionError("Expected rollback");
                    } catch (LifecycleException expected) {
                        check(expected.getCause() instanceof IOException, "Startup error lost");
                        check(lifecycle.state() == LifecycleState.FAILED, "Wrong rollback state");
                        check(expected.failures().size() == 1, "Unexpected rollback failures");
                    }
                } else {
                    lifecycle.start();
                    lifecycle.stop();
                    check(lifecycle.state() == LifecycleState.STOPPED, "Wrong shutdown state");
                }
                check(bus[0].isClosed() && bus[0].subscriptionCount() == 0, "Event bus leaked");
                check(
                    executor[0].snapshot().terminated()
                        && executor[0].snapshot().outstanding() == 0,
                    "Executor leaked"
                );
                check(
                    registry.find(TaskExecutor.class).isEmpty()
                        && registry.find(EventBus.class).isEmpty(),
                    "Bindings leaked"
                );
                check(
                    registry.require(String.class).equals("unrelated"),
                    "Unrelated binding changed"
                );
            }
            external.close();
        }
        System.out.println(
            (fail ? "Rollback" : "Normal shutdown")
                + " with real Container/Lifecycle/Concurrency/Events: OK"
        );
    }

    public static void main(String[] args) {
        run(false);
        run(true);
    }
}
