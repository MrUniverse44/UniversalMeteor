package me.blueslime.meteor.platforms.runtime;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.lifecycle.*;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.events.*;
import me.blueslime.meteor.platforms.scheduler.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlatformRuntimeTest {
    static final NamespacedKey A = NamespacedKey.parse("test:a"), B = NamespacedKey.parse("test:b");

    static PlatformDescriptor descriptor(String name) {
        return new PlatformDescriptor(
            MeteorIdentity.of("host:" + name, "4.0.0"),
            PlatformType.STANDALONE,
            "test",
            "1"
        );
    }

    static ManagedPlatformScheduler scheduler(TaskExecutor executor, Duration timeout) {
        return new ManagedPlatformScheduler(
            new CoreAsyncDispatch(executor, A),
            new SchedulerLimits(10, 5, timeout)
        );
    }

    @Test
    void dependencyOrderingEventsAndOwnedRegistrations() {
        try (var executor = TaskExecutor.io("runtime", TaskLimits.of(4, 8))) {
            var s = scheduler(executor, Duration.ofSeconds(2));
            var steps = new ArrayList<String>();
            var runtime = PlatformRuntime.builder(descriptor("one"), s)
                .add(
                    B,
                    new PlatformModule() {
                        public void start(
                            PlatformServices ps,
                            LifecycleContext context
                        ) {
                            assertEquals("a", ps.services().require(String.class));
                            steps.add("b+");
                        }

                        public void stop(
                            PlatformServices ps,
                            LifecycleContext context
                        ) {
                            assertEquals("a", ps.services().require(String.class));
                            steps.add("b-");
                        }
                    },
                    A
                )
                .add(
                    A,
                    new PlatformModule() {
                        public void start(
                            PlatformServices ps,
                            LifecycleContext context
                        ) {
                            steps.add("a+");
                            context.own(ps.services().register(String.class, "a"));
                        }

                        public void stop(
                            PlatformServices ps,
                            LifecycleContext context
                        ) {
                            steps.add("a-");
                        }
                    }
                )
                .build();
            var seen = new ArrayList<PlatformState>();
            runtime.events()
                .subscribe(PlatformLifecycleEvent.class, A, event -> seen.add(event.current()));
            assertThrows(IllegalStateException.class, runtime::scheduler);
            runtime.start();
            assertSame(s, runtime.scheduler());
            runtime.start();
            runtime.close();
            runtime.close();
            assertEquals(List.of("a+", "b+", "b-", "a-"), steps);
            assertEquals(
                List.of(
                    PlatformState.STARTING,
                    PlatformState.RUNNING,
                    PlatformState.STOPPING,
                    PlatformState.STOPPED
                ),
                seen
            );
            assertThrows(IllegalStateException.class, runtime::start);
            assertTrue(runtime.events().isClosed());
        }
    }

    @Test
    void optInInitializationParallelizesOnlySafeModules() {
        try (var executor = TaskExecutor.io("runtime", TaskLimits.of(4, 8))) {
            var caller = Thread.currentThread();
            var both = new CountDownLatch(2);
            var moduleC = NamespacedKey.parse("test:c");
            try (var runtime = PlatformRuntime.builder(
                descriptor("parallel"),
                scheduler(executor, Duration.ofSeconds(2))
            )
                .parallelStartLimit(2)
                .addParallel(
                    A,
                    (ps, ctx) -> {
                        assertNotSame(caller, Thread.currentThread());
                        ctx.own(ps.services().register(String.class, "a"));
                        both.countDown();
                        assertTrue(both.await(3, TimeUnit.SECONDS));
                    }
                )
                .addParallel(
                    B,
                    (ps, ctx) -> {
                        assertNotSame(caller, Thread.currentThread());
                        ctx.own(ps.services().register(Integer.class, 2));
                        both.countDown();
                        assertTrue(both.await(3, TimeUnit.SECONDS));
                    }
                )
                .add(
                    moduleC,
                    (ps, ctx) -> {
                        assertSame(caller, Thread.currentThread());
                        assertEquals("a", ps.services().require(String.class));
                        assertEquals(2, ps.services().require(Integer.class));
                    },
                    A,
                    B
                )
                .build()) {
                runtime.start();
            }
        }
    }

    @Test
    void startupFailureRollsBackAndClosesScheduler() {
        try (var executor = TaskExecutor.io("runtime", TaskLimits.of(4, 8))) {
            var s = scheduler(executor, Duration.ofSeconds(2));
            var steps = new ArrayList<String>();
            var runtime = PlatformRuntime.builder(descriptor("one"), s)
                .add(
                    A,
                    (ps, c) -> {
                        c.defer("rollback", () -> steps.add("closed"));
                        steps.add("start");
                    }
                )
                .add(
                    B,
                    (ps, c) -> {
                        throw new IllegalArgumentException("failure");
                    },
                    A
                )
                .build();
            assertThrows(LifecycleException.class, runtime::start);
            assertEquals(List.of("start", "closed"), steps);
            assertEquals(PlatformState.FAILED, runtime.state());
            assertTrue(runtime.events().isClosed());
            assertThrows(RejectedExecutionException.class, () -> s.openScope(A));
        }
    }

    @Test
    void blockedRuntimePreservesServicesUntilPhysicalRetirement() throws Exception {
        try (var executor = TaskExecutor.io("runtime", TaskLimits.of(4, 8))) {
            var s = scheduler(executor, Duration.ofMillis(30));
            var steps = new ArrayList<String>();
            var runtime = PlatformRuntime.builder(descriptor("one"), s)
                .add(
                    A,
                    (ps, c) -> {
                        c.own(ps.services().register(String.class, "still here"));
                        c.defer("resource", () -> steps.add("closed"));
                    }
                )
                .build();
            runtime.start();
            var scope = s.openScope(A);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            scope.submit(
                ExecutionTarget.async(),
                c -> {
                    entered.countDown();
                    release.await();
                    return null;
                }
            );
            try {
                assertTrue(entered.await(3, TimeUnit.SECONDS));
                assertThrows(SchedulerShutdownException.class, runtime::close);
                assertEquals(PlatformState.BLOCKED, runtime.state());
                assertTrue(steps.isEmpty());
                assertEquals("still here", runtime.services().require(String.class));
            } finally {
                release.countDown();
                assertTrue(scope.awaitIdle(Duration.ofSeconds(3)));
                runtime.close();
            }
            assertEquals(PlatformState.STOPPED, runtime.state());
            assertEquals(List.of("closed"), steps);
        }
    }

    @Test
    void runtimesDoNotShareContainerOrCapabilities() {
        try (var executor = TaskExecutor.io("runtime", TaskLimits.of(4, 8))) {
            var key = CapabilityKey.of("test:feature", String.class);
            try (var one = PlatformRuntime.builder(
                descriptor("one"),
                scheduler(executor, Duration.ofSeconds(2))
            )
                .capabilities(
                    PlatformCapabilities.builder().add(key, "one").build()
                )
                .build();
                var two = PlatformRuntime.builder(
                    descriptor("two"),
                    scheduler(executor, Duration.ofSeconds(2))
                )
                    .build()) {
                one.start();
                two.start();
                one.services().register(String.class, "one");
                assertTrue(two.services().find(String.class).isEmpty());
                assertTrue(two.capability(key).isEmpty());
                assertEquals("one", one.capability(key).orElseThrow());
            }
        }
    }
}
