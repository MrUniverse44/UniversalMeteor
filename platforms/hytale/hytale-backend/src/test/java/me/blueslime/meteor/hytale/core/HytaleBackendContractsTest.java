package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.HytaleServer;
import com.hypixel.hytale.server.core.command.system.CommandRegistry;
import com.hypixel.hytale.server.core.event.events.player.PlayerSetupConnectEvent;
import com.hypixel.hytale.server.core.universe.PlayerRef;
import me.blueslime.meteor.platforms.api.scheduler.*;
import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.junit.jupiter.api.Assertions.*;

class HytaleBackendContractsTest {
    @Test
    void verifiedOfficialSdkAndNativeReferralOverload() throws Exception {
        assertEquals("0.8.3", HytaleServer.class.getPackage().getImplementationVersion());
        assertNotNull(PlayerRef.class.getMethod("referToServer", String.class, int.class));
        assertNotNull(
            PlayerSetupConnectEvent.class.getMethod("referToServer", String.class, int.class)
        );
        assertNotNull(
            CommandRegistry.class.getMethod(
                "registerCommand",
                com.hypixel.hytale.server.core.command.system.AbstractCommand.class
            )
        );
        assertEquals(
            "demo:tool say \"hello world\"",
            HytaleCommands.tail("/meteor demo:tool say \"hello world\"", "meteor")
        );
        assertEquals("demo:tool", HytaleCommands.tail("demo:tool", "meteor"));
        assertEquals("", HytaleCommands.tail("meteor  ", "meteor"));
    }

    @Test
    void queuedEntityDispatchRejectsReplacedSessionOrMovedWorld() throws Exception {
        UUID world = UUID.randomUUID(), entity = UUID.randomUUID();
        var lane = new HytaleDispatchTest.Lane();
        var current = new AtomicReference<>(new HytaleEntityDispatch.Bound(new Object(), world));
        try (var worlds = new HytaleDispatch(id -> lane, Duration.ofSeconds(3));
            var entities = new HytaleEntityDispatch(id -> current.get(), worlds)) {
            var target = ExecutionTarget.entity(entity);
            assertTrue(entities.supports(target, ScheduleDelay.immediate()));
            assertFalse(entities.supports(target, ScheduleDelay.ticks(1)));
            var count = new AtomicInteger();
            var rejected = new AtomicReference<Throwable>();
            entities.dispatch(
                target,
                ScheduleDelay.immediate(),
                count::incrementAndGet,
                rejected::set
            );
            current.set(new HytaleEntityDispatch.Bound(new Object(), world));
            lane.task.run();
            assertInstanceOf(RejectedExecutionException.class, rejected.get());
            assertEquals(0, count.get());
            rejected.set(null);
            entities.dispatch(
                target,
                ScheduleDelay.immediate(),
                count::incrementAndGet,
                rejected::set
            );
            current.set(
                new HytaleEntityDispatch.Bound(current.get().identity(), UUID.randomUUID())
            );
            lane.task.run();
            assertInstanceOf(RejectedExecutionException.class, rejected.get());
            assertEquals(0, count.get());
            entities.dispatch(
                target,
                ScheduleDelay.immediate(),
                count::incrementAndGet,
                ex -> fail(ex)
            );
            lane.task.run();
            assertEquals(1, count.get());
        }
    }
}
