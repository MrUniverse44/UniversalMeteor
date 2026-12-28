package me.blueslime.meteor.extensions.runtime.host;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.extensions.loader.*;
import me.blueslime.meteor.extensions.runtime.*;
import java.nio.file.*;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MountedExtensionsTest {
    @TempDir
    Path root;

    @Test
    void noAutoLoadingAndSafeRelativeInput() throws Exception {
        Path extensions = Files.createDirectory(root.resolve("extensions"));
        Files.writeString(extensions.resolve("bad.jar"), "bad");
        try (var io = TaskExecutor.io("mounted", TaskLimits.of(2, 8));
            var timers = new TimerScheduler("mounted", io, TimerLimits.of(8));
            var bus = new EventBus();
            var services = new ServiceContainer();
            var mount = new MountedExtensions(
                root,
                LoadEnvironment.standalone(MeteorVersion.parse("4.0.0")),
                LoaderLimits.defaults(),
                RuntimeOptions.defaults(),
                io,
                timers,
                bus,
                services
            )) {
            var id = NamespacedKey.parse("test:bad");
            assertTrue(mount.snapshots().isEmpty());
            assertThrows(java.io.IOException.class, () -> mount.install(id, Path.of("../bad.jar")));
            assertFalse(mount.install(id, Path.of("bad.jar")).successful());
            mount.quiesce();
            assertEquals(OperationReport.Outcome.REJECTED, mount.reload(id).outcome());
        }
        assertTrue(Files.isRegularFile(extensions.resolve("bad.jar")));
        try (var children = Files.list(root.resolve(".meteor-stage"))) {
            assertEquals(0, children.count());
        }
    }
}
