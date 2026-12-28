package me.blueslime.meteor.bukkit.packetevents.entities;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.PlayerSnapshot;
import me.blueslime.meteor.minecraft.virtualentities.api.*;
import java.util.*;
import java.time.Instant;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketInteractionDispatchTest {
    @Test
    void callbackRunsInOwnedWorkerAndStaleInterestIsSuppressed() throws Exception {
        var viewer = UUID.randomUUID();
        var session = UUID.randomUUID();
        var logical = UUID.randomUUID();
        var received = new LinkedBlockingQueue<VirtualInteraction>();
        try (var io = TaskExecutor.io("packet-interactions", TaskLimits.of(2, 8));
            var dispatch = new PacketInteractionDispatch(
                io,
                NamespacedKey.parse("test:interaction"),
                8,
                e -> {
                    throw new AssertionError(e);
                }
            )) {
            var listener = dispatch.subscribe(
                event -> {
                    assertTrue(Thread.currentThread().isVirtual());
                    received.add(event);
                }
            );
            var event = new VirtualInteraction(
                viewer,
                session,
                logical,
                VirtualInteraction.Kind.INTERACT_AT,
                Optional.of(VirtualInteraction.Hand.MAIN),
                Optional.of(new VirtualInteraction.Hit(.5f, .5f, .5f))
            );
            dispatch.publish(event, () -> false);
            dispatch.publish(event, () -> true);
            assertEquals(event, received.poll(2, TimeUnit.SECONDS));
            assertNull(received.poll(100, TimeUnit.MILLISECONDS));
            listener.close();
            dispatch.publish(event, () -> true);
            assertNull(received.poll(100, TimeUnit.MILLISECONDS));
        }
    }

    @Test
    void rejectsMalformedIntentAndStaleDistantViewer() {
        var world = new WorldId(NamespacedKey.parse("minecraft:overworld"));
        var here = new MinecraftLocation(world, 0, 64, 0, 0, 0);
        var now = Instant.now();
        var entity = new VirtualEntity(
            UUID.randomUUID(),
            VirtualEntity.Kind.INTERACTION,
            here,
            false,
            false,
            Optional.empty(),
            false
        );
        var viewer = new PlayerId(UUID.randomUUID());
        var session = UUID.randomUUID();
        assertTrue(
            PacketInteractionDispatch.nearby(
                new PlayerSnapshot(
                    viewer,
                    session,
                    "player",
                    Optional.empty(),
                    Optional.of(here),
                    Locale.US,
                    now
                ),
                entity,
                now
            )
        );
        assertFalse(
            PacketInteractionDispatch.nearby(
                new PlayerSnapshot(
                    viewer,
                    session,
                    "player",
                    Optional.empty(),
                    Optional.of(here),
                    Locale.US,
                    now.minusSeconds(3)
                ),
                entity,
                now
            )
        );
        assertFalse(
            PacketInteractionDispatch.nearby(
                new PlayerSnapshot(
                    viewer,
                    session,
                    "player",
                    Optional.empty(),
                    Optional.of(new MinecraftLocation(world, 9, 64, 0, 0, 0)),
                    Locale.US,
                    now
                ),
                entity,
                now
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new VirtualInteraction.Hit(Float.NaN, 0, 0)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new VirtualInteraction(
                viewer.value(),
                session,
                entity.id(),
                VirtualInteraction.Kind.ATTACK,
                Optional.of(VirtualInteraction.Hand.MAIN),
                Optional.empty()
            )
        );
    }
}
