package me.blueslime.meteor.minecraft.skins.runtime;

import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkinRuntimeTest {
    @Test
    void coalescesAndCachesAbsence() throws Exception {
        var calls = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        SkinProvider provider = key -> {
            calls.incrementAndGet();
            assertTrue(Thread.currentThread().isVirtual());
            entered.countDown();
            release.await();
            return Optional.empty();
        };
        try (var io = TaskExecutor.io("skins-test", TaskLimits.of(2, 8));
            var service = new CachedSkinService(
                io,
                NamespacedKey.parse("test:skins"),
                List.of(provider),
                8,
                Duration.ofMinutes(1),
                Duration.ofMinutes(1)
            )) {
            var query = new SkinRequest.PlayerName("Steve");
            var first = service.resolve(query);
            assertTrue(entered.await(2, TimeUnit.SECONDS));
            var second = service.resolve(new SkinRequest.PlayerName("STEVE"));
            release.countDown();
            assertTrue(first.toCompletableFuture().get(2, TimeUnit.SECONDS).isEmpty());
            assertTrue(second.toCompletableFuture().get(2, TimeUnit.SECONDS).isEmpty());
            assertTrue(service.resolve(query).toCompletableFuture().join().isEmpty());
            assertEquals(1, calls.get());
            service.invalidate(query);
            service.resolve(query).toCompletableFuture().join();
            assertEquals(2, calls.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void headArtAlphaLayer() throws Exception {
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(8, 8, 0xff0000ff);
        image.setRGB(40, 8, 0xffff0000);
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "PNG", out);
        var base = SkinHeadArt.render(out.toByteArray(), false);
        var hat = SkinHeadArt.render(out.toByteArray(), true);
        assertEquals(8, hat.size());
        assertEquals(8, hat.getFirst().plain().length());
        assertEquals(0x0000ff, base.getFirst().spans().getFirst().style().rgb());
        assertEquals(0xff0000, hat.getFirst().spans().getFirst().style().rgb());
    }

    @Test
    void rejectionDoesNotPoisonCacheAndInvalidationDoesNotOveradmit() throws Exception {
        var owner = NamespacedKey.parse("test:skins");
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        SkinProvider provider = request -> {
            calls.incrementAndGet();
            entered.countDown();
            release.await();
            return Optional.empty();
        };
        try (var io = TaskExecutor.io("skins", TaskLimits.of(1, 1));
            var service = new CachedSkinService(
                io,
                owner,
                List.of(provider),
                1,
                Duration.ofMinutes(1),
                Duration.ofSeconds(10)
            )) {
            var blockerRelease = new CountDownLatch(1);
            var blockerEntered = new CountDownLatch(1);
            var blocker = io.submit(
                token -> {
                    blockerEntered.countDown();
                    blockerRelease.await();
                    return null;
                }
            );
            assertTrue(blockerEntered.await(2, TimeUnit.SECONDS));
            var query = new SkinRequest.PlayerName("Steve");
            try {
                assertThrows(
                    ExecutionException.class,
                    () -> service.resolve(query)
                        .toCompletableFuture()
                        .get(2, TimeUnit.SECONDS)
                );
            } finally {
                blockerRelease.countDown();
                blocker.await(Duration.ofSeconds(2));
            }
            var first = service.resolve(query).toCompletableFuture();
            try {
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                service.invalidate(query);
                assertThrows(
                    ExecutionException.class,
                    () -> service.resolve(query)
                        .toCompletableFuture()
                        .get(2, TimeUnit.SECONDS)
                );
                assertEquals(1, calls.get());
            } finally {
                release.countDown();
            }
            assertTrue(first.get(2, TimeUnit.SECONDS).isEmpty());
            assertTrue(
                service.resolve(query)
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS)
                    .isEmpty()
            );
            assertEquals(2, calls.get());
        } finally {
            release.countDown();
        }
    }
}
