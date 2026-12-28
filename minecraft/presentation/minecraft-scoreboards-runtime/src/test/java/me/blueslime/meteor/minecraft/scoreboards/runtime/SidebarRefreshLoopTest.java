package me.blueslime.meteor.minecraft.scoreboards.runtime;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.core.time.*;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.players.api.*;
import me.blueslime.meteor.minecraft.scoreboards.api.SidebarFrame;
import me.blueslime.meteor.minecraft.scoreboards.catalog.SidebarCatalog;
import me.blueslime.meteor.text.api.Text;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SidebarRefreshLoopTest {
    @Test
    void skipsEqualFramesAndFencesReconnectAndOutstandingCapture() throws Exception {
        var id = new PlayerId(UUID.randomUUID());
        var first = player(id);
        var view = new AtomicReference<>(new PlayerDirectory.View(1, Map.of(id, first)));
        PlayerDirectory directory = view::get;
        var catalog = new SidebarCatalog();
        catalog.replace(
            List.of(
                new SidebarCatalog.Definition(
                    NamespacedKey.parse("test:lobby"),
                    1,
                    Optional.empty(),
                    c -> true,
                    c -> Text.plain("Lobby"),
                    List.of()
                )
            )
        );
        var captures = new LinkedBlockingQueue<CompletableFuture<SidebarRefreshLoop.Captured>>();
        var renders = new LinkedBlockingQueue<PlayerSnapshot>();
        var errors = new LinkedBlockingQueue<Throwable>();
        var port = new SidebarRefreshLoop.Port() {
            public CompletionStage<SidebarRefreshLoop.Captured> capture(
                PlayerSnapshot expected
            ) {
                var future = new CompletableFuture<SidebarRefreshLoop.Captured>();
                captures.add(future);
                return future;
            }

            public CompletionStage<Void> render(
                PlayerSnapshot expected,
                SidebarRefreshLoop.Captured context,
                Optional<SidebarFrame> frame
            ) {
                assertEquals("Lobby", frame.orElseThrow().title().plain());
                renders.add(expected);
                return CompletableFuture.completedFuture(null);
            }
        };
        try (var io = TaskExecutor.io("sidebar-test", TaskLimits.of(2, 8));
            var timer = new TimerScheduler("sidebar-test", io, TimerLimits.of(16));
            var loop = new SidebarRefreshLoop(
                directory,
                catalog,
                port,
                io,
                timer,
                NamespacedKey.parse("test:refresh"),
                10,
                10,
                2,
                Duration.ofSeconds(2),
                errors::add
            )) {
            loop.tick();
            var capture = captures.poll(2, TimeUnit.SECONDS);
            assertNotNull(capture);
            loop.tick();
            assertNull(captures.poll(100, TimeUnit.MILLISECONDS));
            capture.complete(captured(first));
            assertEquals(first, renders.poll(2, TimeUnit.SECONDS));
            awaitIdle(loop);
            loop.tick();
            captures.poll(2, TimeUnit.SECONDS).complete(captured(first));
            awaitIdle(loop);
            assertNull(renders.poll(100, TimeUnit.MILLISECONDS));
            loop.tick();
            var stale = captures.poll(2, TimeUnit.SECONDS);
            var second = player(id);
            view.set(new PlayerDirectory.View(2, Map.of(id, second)));
            loop.tick();
            var current = captures.poll(2, TimeUnit.SECONDS);
            stale.complete(captured(first));
            current.complete(captured(second));
            assertEquals(second, renders.poll(2, TimeUnit.SECONDS));
            awaitIdle(loop);
            assertTrue(errors.isEmpty());
            loop.tick();
            var pending = captures.poll(2, TimeUnit.SECONDS);
            var stopped = loop.stop().toCompletableFuture();
            assertFalse(stopped.isDone());
            pending.complete(captured(second));
            stopped.get(2, TimeUnit.SECONDS);
        }
    }

    private static PlayerSnapshot player(PlayerId id) {
        return new PlayerSnapshot(
            id,
            UUID.randomUUID(),
            "Viewer",
            Optional.empty(),
            Optional.empty(),
            Locale.US,
            Instant.now()
        );
    }

    private static SidebarRefreshLoop.Captured captured(PlayerSnapshot p) {
        return new SidebarRefreshLoop.Captured(
            p.session(),
            ActionContext.player(p.id().value(), Map.of())
        );
    }

    private static void awaitIdle(SidebarRefreshLoop loop) throws InterruptedException {
        long deadline = System.nanoTime() + 2_000_000_000L;
        while (loop.pending() != 0 && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertEquals(0, loop.pending());
    }
}
