package me.blueslime.meteor.platforms.runtime.host;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.core.time.TimerLimits;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import me.blueslime.meteor.platforms.events.PlatformHostEvent;
import java.time.Duration;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class PlatformHostTest {
    @TempDir
    Path root;
    final NamespacedKey owner = NamespacedKey.parse("test:native"),
        dep = NamespacedKey.parse("test:dependency");

    PlatformHost.Builder builder(AtomicBoolean control) {
        var id = MeteorIdentity.of("test:host", "1.0.0");
        var d = new PlatformDescriptor(id, PlatformType.BUKKIT, "fixture", "1.21");
        var timeout = Duration.ofMillis(80);
        return PlatformHost.builder(
            d,
            root,
            MeteorLogger.jul(id.id(), java.util.logging.Logger.getLogger("test")),
            io -> new ManagedPlatformScheduler(
                new CoreAsyncDispatch(io, owner),
                new SchedulerLimits(8, 4, timeout)
            )
        )
            .options(
                new HostOptions(
                    new TaskLimits(2, 8, timeout),
                    new TaskLimits(1, 4, timeout),
                    new TimerLimits(8, timeout),
                    timeout
                )
            )
            .controlCaller(control::get);
    }

    @Test
    void threadPolicyFeatureOrderAndBlockedRetry() {
        var control = new AtomicBoolean(false);
        var unblocked = new AtomicBoolean();
        var states = new ArrayList<PlatformState>();
        var dependency = HostFeature.of(
            dep,
            ctx -> new HostFeature.Session() {
                public void start() {
                    ctx.services().register(String.class, "alive");
                }
            }
        );
        var feature = HostFeature.of(
            owner,
            ctx -> new HostFeature.Session() {
                public void start() {
                    assertEquals("alive", ctx.services().require(String.class));
                }

                public void quiesce() {
                    if (!unblocked.get()) {
                        throw new IllegalStateException("running native work");
                    }
                }

                public void close() {
                    assertEquals("alive", ctx.services().require(String.class));
                }
            },
            dep
        );
        var host = builder(control).feature(feature).feature(dependency).build();
        host.events().subscribe(PlatformHostEvent.class, owner, e -> states.add(e.current()));
        assertThrows(IllegalStateException.class, host::start);
        assertEquals(PlatformState.NEW, host.state());
        control.set(true);
        host.start();
        var context = host.context();
        try {
            assertThrows(IllegalStateException.class, host::close);
            assertEquals(PlatformState.BLOCKED, host.state());
            assertEquals("alive", context.services().require(String.class));
        } finally {
            unblocked.set(true);
            host.close();
        }
        assertEquals(
            List.of(
                PlatformState.STARTING,
                PlatformState.RUNNING,
                PlatformState.STOPPING,
                PlatformState.BLOCKED,
                PlatformState.STOPPING,
                PlatformState.STOPPED
            ),
            states
        );
    }

    @Test
    void startFailureRetiresTrackedSession() {
        var calls = new ArrayList<String>();
        var feature = HostFeature.of(
            owner,
            ctx -> new HostFeature.Session() {
                public void start() {
                    calls.add("start");
                    throw new IllegalStateException("failure");
                }

                public void quiesce() {
                    calls.add("quiesce");
                }

                public void close() {
                    calls.add("close");
                }
            }
        );
        var host = builder(new AtomicBoolean(true)).feature(feature).build();
        assertThrows(IllegalStateException.class, host::start);
        assertEquals(PlatformState.FAILED, host.state());
        assertEquals(List.of("start", "quiesce", "close"), calls);
    }

    @Test
    void graphValidation() {
        var f = HostFeature.of(owner, ctx -> new HostFeature.Session() {}, dep);
        assertThrows(
            IllegalArgumentException.class,
            () -> builder(new AtomicBoolean(true)).feature(f).build()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> builder(new AtomicBoolean(true))
                .feature(f)
                .feature(
                    HostFeature.of(
                        dep,
                        ctx -> new HostFeature.Session() {},
                        owner
                    )
                )
                .build()
        );
    }
}
