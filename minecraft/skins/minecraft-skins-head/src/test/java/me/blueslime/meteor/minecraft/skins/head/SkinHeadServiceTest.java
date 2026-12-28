package me.blueslime.meteor.minecraft.skins.head;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.minecraft.skins.runtime.CachedSkinService;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SkinHeadServiceTest {
    @Test
    void bothOverlayVariantsShareDownloadAndDecode() throws Exception {
        var owner = NamespacedKey.parse("test:heads");
        var texture = SkinTexture.ofHash("a".repeat(64));
        var image = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(8, 8, 0xffff0000);
        image.setRGB(40, 8, 0xff0000ff);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var downloads = new AtomicInteger();
        try (var io = TaskExecutor.io("heads", TaskLimits.of(1, 8));
            var skins = new CachedSkinService(
                io,
                owner,
                List.of(request -> Optional.of(texture)),
                16,
                Duration.ofMinutes(1),
                Duration.ofSeconds(10)
            );
            var heads = new SkinHeadService(
                skins,
                t -> {
                    downloads.incrementAndGet();
                    entered.countDown();
                    release.await();
                    return bytes.toByteArray();
                },
                io,
                owner.child("head"),
                4,
                Duration.ofMinutes(1)
            )) {
            try {
                var request = new SkinRequest.PlayerName("Steve");
                var first = heads.resolve(request, false).toCompletableFuture();
                assertTrue(entered.await(2, TimeUnit.SECONDS));
                var second = heads.resolveTexture(texture, true).toCompletableFuture();
                release.countDown();
                var a = first.get(2, TimeUnit.SECONDS).orElseThrow();
                var b = second.get(2, TimeUnit.SECONDS);
                assertEquals(8, a.size());
                assertEquals(8, b.size());
                assertNotEquals(a, b);
                assertSame(a, heads.cached(texture, false).orElseThrow());
                assertSame(b, heads.cached(texture, true).orElseThrow());
                assertEquals(1, downloads.get());
            } finally {
                release.countDown();
            }
        }
    }

    @Test
    void invalidImageNotCached() throws Exception {
        var owner = NamespacedKey.parse("test:heads");
        var texture = SkinTexture.ofHash("b".repeat(64));
        var calls = new AtomicInteger();
        try (var io = TaskExecutor.io("heads", TaskLimits.of(1, 4));
            var skins = new CachedSkinService(
                io,
                owner,
                List.of(),
                4,
                Duration.ofMinutes(1),
                Duration.ofSeconds(1)
            );
            var heads = new SkinHeadService(
                skins,
                t -> {
                    calls.incrementAndGet();
                    return new byte[0];
                },
                io,
                owner.child("head"),
                4,
                Duration.ofMinutes(1)
            )) {
            assertThrows(
                ExecutionException.class,
                () -> heads.resolveTexture(texture, false).toCompletableFuture().get()
            );
            assertThrows(
                ExecutionException.class,
                () -> heads.resolveTexture(texture, true).toCompletableFuture().get()
            );
            assertEquals(2, calls.get());
            assertTrue(heads.cached(texture, true).isEmpty());
        }
    }
}
