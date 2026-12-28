package me.blueslime.meteor.bukkit.worlds;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.scheduler.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;
import static org.junit.jupiter.api.Assertions.*;

class WorldsTest {
    private final NamespacedKey owner = NamespacedKey.parse("test:world");
    private final ChunkRef ref = new ChunkRef(NamespacedKey.parse("minecraft:overworld"), UUID.randomUUID(), -1, -2);

    static final class Dispatch implements SchedulerDispatch {
        boolean on, allow = true;
        ExecutionTarget expected;

        public boolean supports(ExecutionTarget target, ScheduleDelay delay) {
            return target instanceof ExecutionTarget.Region;
        }

        public boolean isOn(ExecutionTarget target) {
            return on && allow && Objects.equals(target, expected);
        }

        public Ticket dispatch(
            ExecutionTarget target,
            ScheduleDelay delay,
            Runnable run,
            Consumer<Throwable> reject
        ) {
            expected = target;
            on = true;
            try {
                run.run();
            } finally {
                on = false;
            }
            return () -> {};
        }
    }

    static final class Native implements BukkitWorlds.NativeChunk {
        final Map<ChunkPatch.Position, String> values = new HashMap<>();
        int writes;
        boolean fail;

        public int height(int x, int z) {
            return z * 16 + x;
        }

        public int minHeight() {
            return -64;
        }

        public int maxHeight() {
            return 320;
        }

        public String material(ChunkPatch.Position p) {
            return values.getOrDefault(p, "STONE");
        }

        public void set(ChunkPatch.Position p, ChunkPatch.Material m) {
            if (fail && writes == 1) {
                throw new IllegalStateException("native");
            }
            writes++;
            values.put(p, m.name());
        }
    }

    private ChunkPatch.Change change(int x, int y) {
        return new ChunkPatch.Change(
            new ChunkPatch.Position(x, y, 0),
            ChunkPatch.Material.STONE,
            ChunkPatch.Material.DIRT
        );
    }

    @Test
    void detachedCoordinatesAndPatchBounds() {
        assertEquals(-16, ref.x(0));
        assertEquals(-1, ref.x(15));
        assertEquals(-32, ref.z(0));
        assertThrows(IndexOutOfBoundsException.class, () -> ref.x(16));
        assertThrows(
            ArithmeticException.class,
            () -> new ChunkRef(ref.world(), ref.worldId(), Integer.MAX_VALUE, 0)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new ChunkPatch(ref, List.of(change(0, 0), change(0, 0)))
        );
    }

    @Test
    void checksAffinityAndReturnsDetachedHeights() {
        var dispatch = new Dispatch();
        var nativeChunk = new Native();
        try (var scheduler = new ManagedPlatformScheduler(dispatch, SchedulerLimits.of(8, 4));
            var worlds = new BukkitWorlds(
                scheduler,
                owner,
                key -> {
                    assertTrue(dispatch.on);
                    assertEquals(ref, key);
                    return nativeChunk;
                }
            )) {
            var heights = worlds.heights(ref).result().toCompletableFuture().join();
            assertEquals(255, heights.height(15, 15));
            heights.heights()[255] = 0;
            assertEquals(255, heights.height(15, 15));
            dispatch.allow = false;
            var failure = assertThrows(
                RuntimeException.class,
                () -> worlds.heights(ref).result().toCompletableFuture().join()
            );
            assertTrue(
                failure instanceof CancellationException
                    || failure.getCause() instanceof CancellationException
            );
        }
    }

    @Test
    void checksAllBeforeMutationAndReportsConflicts() {
        var dispatch = new Dispatch();
        var nativeChunk = new Native();
        try (var scheduler = new ManagedPlatformScheduler(dispatch, SchedulerLimits.of(8, 4));
            var worlds = new BukkitWorlds(scheduler, owner, key -> nativeChunk)) {
            assertThrows(
                CompletionException.class,
                () -> worlds.apply(new ChunkPatch(ref, List.of(change(0, 0), change(1, 320))))
                    .result()
                    .toCompletableFuture()
                    .join()
            );
            assertEquals(0, nativeChunk.writes);
            nativeChunk.values.put(change(1, 0).position(), "DIRT");
            var result = worlds.apply(new ChunkPatch(ref, List.of(change(0, 0), change(1, 0))))
                .result()
                .toCompletableFuture()
                .join();
            assertTrue(result.conflict());
            assertEquals(0, nativeChunk.writes);
            nativeChunk.values.clear();
            var success = worlds.apply(new ChunkPatch(ref, List.of(change(0, 0), change(1, 0))))
                .result()
                .toCompletableFuture()
                .join();
            assertFalse(success.conflict());
            assertEquals(2, success.changed());
            nativeChunk.writes = 0;
            nativeChunk.values.clear();
            nativeChunk.fail = true;
            var partial = assertThrows(
                CompletionException.class,
                () -> worlds.apply(
                    new ChunkPatch(
                        ref,
                        List.of(change(0, 0), change(1, 0))
                    )
                )
                    .result()
                    .toCompletableFuture()
                    .join()
            );
            assertEquals(
                1,
                assertInstanceOf(BukkitWorlds.PartialPatchException.class, partial.getCause())
                    .completed()
            );
        }
    }
}
