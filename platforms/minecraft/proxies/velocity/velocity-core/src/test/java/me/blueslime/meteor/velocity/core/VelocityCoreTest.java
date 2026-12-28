package me.blueslime.meteor.velocity.core;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.MeteorLogger;
import me.blueslime.meteor.platforms.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import me.blueslime.meteor.proxy.common.ProxyCore;
import me.blueslime.meteor.velocity.scheduler.VelocitySchedulers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import static org.junit.jupiter.api.Assertions.*;

class VelocityCoreTest {
    @TempDir
    Path root;

    @Test
    void sharedProxyHostIsolatedAndVirtualAsync() throws Exception {
        var id = MeteorIdentity.of("test:proxy", "1.0.0");
        var descriptor = new PlatformDescriptor(id, PlatformType.VELOCITY, "fixture", "3.3.0");
        try (var host = ProxyCore.builder(
            descriptor,
            root,
            MeteorLogger.jul(
                id.id(),
                java.util.logging.Logger.getLogger("test")
            ),
            io -> VelocitySchedulers.virtual(
                id.id(),
                io,
                SchedulerLimits.of(8, 4)
            )
        )
            .build()) {
            host.start();
            assertEquals(PlatformState.RUNNING, host.state());
            try (var scope = host.scheduler().openScope(id.id())) {
                assertTrue(
                    scope.submit(
                        ExecutionTarget.async(),
                        c -> Thread.currentThread().isVirtual()
                    )
                        .result()
                        .toCompletableFuture()
                        .get(3, TimeUnit.SECONDS)
                );
            }
            assertFalse(
                host.scheduler().supports(ExecutionTarget.global(), ScheduleDelay.immediate())
            );
        }
    }

    @Test
    void exactNativeRegistryCallbacksPresent() throws Exception {
        assertNotNull(
            VelocityEvents.Listener.class.getMethod(
                "registered",
                com.velocitypowered.api.event.proxy.server.ServerRegisteredEvent.class
            )
        );
        assertNotNull(
            VelocityEvents.Listener.class.getMethod(
                "unregistered",
                com.velocitypowered.api.event.proxy.server.ServerUnregisteredEvent.class
            )
        );
    }
}
