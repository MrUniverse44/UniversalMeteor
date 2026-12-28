package me.blueslime.meteor.fabric.core;

import net.fabricmc.loader.api.*;
import net.fabricmc.loader.api.metadata.ModMetadata;
import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.logging.*;
import me.blueslime.meteor.platforms.api.PlatformType;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.SchedulerLimits;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Path;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class FabricCoreTest {
    @SuppressWarnings("unchecked")
    private static <T> T fake(Class<T> type, Function<String, Object> methods) {
        return (T) Proxy.newProxyInstance(
            type.getClassLoader(),
            new Class<?>[] { type },
            (proxy, method, args) -> methods.apply(method.getName())
        );
    }

    private static ModContainer mod(String id, String version) throws Exception {
        var parsed = Version.parse(version);
        var meta = fake(
            ModMetadata.class,
            key -> switch (key) {
            case "getId", "getName" -> id;
            case "getVersion" -> parsed;
            default -> throw new AssertionError(key);
            }
        );
        return fake(
            ModContainer.class,
            key -> {
                if (key.equals("getMetadata")) {
                    return meta;
                }
                throw new AssertionError(key);
            }
        );
    }

    @Test
    void hostUsesNativeMetadataAndAsyncOnly(@TempDir Path directory) throws Exception {
        var mods = new ArrayList<>(
            List.of(mod("minecraft", "1.21.11"), mod("fabricloader", "0.18.6"))
        );
        var loader = fake(
            FabricLoader.class,
            key -> {
                if (key.equals("getAllMods")) {
                    return mods;
                }
                throw new AssertionError(key);
            }
        );
        var identity = MeteorIdentity.of("test:fabric", "1.0.0");
        try (var host = FabricCore.builder(
            loader,
            directory,
            identity,
            new MeteorLogger(identity.id(), LogSink.disabled()),
            () -> true,
            SchedulerLimits.of(16, 8)
        )
            .build()
            .start()) {
            mods.clear();
            assertEquals(PlatformType.FABRIC, host.descriptor().type());
            assertEquals("1.21.11", host.descriptor().hostVersion());
            assertEquals(
                "0.18.6",
                host.capability(FabricCore.LOADED_MODS)
                    .orElseThrow()
                    .find("fabricloader")
                    .orElseThrow()
                    .version()
            );
            assertFalse(
                host.scheduler().supports(ExecutionTarget.global(), ScheduleDelay.immediate())
            );
            assertFalse(host.scheduler().supports(ExecutionTarget.async(), ScheduleDelay.ticks(1)));
            try (var scope = host.scheduler().openScope(identity.id())) {
                assertTrue(
                    scope.submit(
                        ExecutionTarget.async(),
                        ignored -> Thread.currentThread().isVirtual()
                    )
                        .result()
                        .toCompletableFuture()
                        .get(5, TimeUnit.SECONDS)
                );
            }
        }
    }

    @Test
    void duplicateIdsFailInsteadOfOverwriting() throws Exception {
        var original = mod("a", "1").getMetadata();
        var duplicate = mod("a", "2").getMetadata();
        assertThrows(
            IllegalStateException.class,
            () -> FabricCore.captureMetadata(List.of(original, duplicate))
        );
    }
}
