package me.blueslime.meteor.minecraft.status.refresh;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.*;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.StatusRouter;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import me.blueslime.meteor.platforms.runtime.host.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.standalone.scheduler.StandaloneSchedulers;
import me.blueslime.meteor.text.api.Text;

import java.nio.file.Path;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class StatusRefreshTest {
    @TempDir
    Path root;
    static final NamespacedKey PROVIDER = NamespacedKey.parse("test:publisher");
    static final NamespacedKey OWNER = NamespacedKey.parse("test:host");

    @Test
    void producerOffLanePublicationOnLaneFailureRecoveryAndCachedPing() throws Exception {
        var producerCalls = new AtomicInteger();
        var published = new CountDownLatch(2);
        var failed = new CountDownLatch(1);
        var pending = new AtomicInteger();
        var affinity = new AtomicBoolean();
        var router = new StatusRouter<String>(s -> s.description().plain());
        var provider = HostFeature.of(
            PROVIDER,
            ctx -> new HostFeature.Session() {
                @Override
                public void start() {
                    ctx.services()
                        .register(
                            StatusPublisher.class,
                            rules -> {
                                affinity.set(
                                    ctx.scheduler()
                                        .isOn(
                                            ExecutionTarget
                                                .global()
                                        )
                                );
                                assertEquals(
                                    1,
                                    pending.incrementAndGet()
                                );
                                try {
                                    boolean applied = router.replace(rules);
                                    Thread.sleep(
                                        100
                                    ); // simulate slow
                                                       // native preparation.
                                                       // worker must not
                                                       // queue generations
                                    published.countDown();
                                    return applied;
                                } finally {
                                    pending.decrementAndGet();
                                }
                            }
                        );
                }

                @Override
                public void close() {
                    router.close();
                }
            }
        );
        var refresh = StatusRefresh.feature(
            ctx -> () -> {
                assertFalse(ctx.scheduler().isOn(ExecutionTarget.global()));
                int n = producerCalls.incrementAndGet();
                if (n == 2) {
                    failed.countDown();
                    throw new IllegalStateException(
                        "simulated unavailable source"
                    );
                }
                var snapshot = new StatusSnapshot(
                    Text.plain("Generation " + n),
                    new StatusSnapshot.Version("v4", 767),
                    Optional.empty(),
                    Optional.empty()
                );
                return new StatusRules(
                    List.of(),
                    snapshot,
                    Duration.ofSeconds(1),
                    Duration.ofSeconds(1)
                );
            },
            Duration.ofMillis(20),
            ExecutionTarget.global(),
            PROVIDER
        );
        var descriptor = new PlatformDescriptor(
            MeteorIdentity.of("test:host", "1.0.0"),
            PlatformType.STANDALONE,
            "fixture",
            "1"
        );
        try (var host = PlatformHost.builder(
            descriptor,
            root,
            new MeteorLogger(OWNER, LogSink.disabled()),
            io -> StandaloneSchedulers.create(
                OWNER,
                io,
                new SchedulerLimits(32, 16, Duration.ofSeconds(2))
            )
        )
            .feature(provider)
            .feature(refresh)
            .build()
            .start()) {
            assertTrue(failed.await(3, TimeUnit.SECONDS));
            assertTrue(published.await(3, TimeUnit.SECONDS));
            var health = host.context().services().require(StatusRefresh.class);
            for (int i = 0; i < 10_000; i++) {
                assertTrue(router.select(StatusRequest.unknown()).isPresent());
            }
            assertTrue(affinity.get());
            assertTrue(health.health().coalesced() > 0);
            assertTrue(health.health().failures() > 0);
            assertTrue(producerCalls.get() < 100);
        }
        int after = producerCalls.get();
        Thread.sleep(100);
        assertEquals(after, producerCalls.get(), "retired producer");
        assertTrue(router.select(StatusRequest.unknown()).isEmpty());
    }
}
