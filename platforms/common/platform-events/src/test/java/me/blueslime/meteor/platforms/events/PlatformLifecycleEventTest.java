package me.blueslime.meteor.platforms.events;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.core.events.EventBus;
import me.blueslime.meteor.platforms.api.*;
import java.time.Instant;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlatformLifecycleEventTest {
    @Test
    void publishesExactImmutableLifecycleNotification() {
        try (var bus = new EventBus()) {
            var descriptor = new PlatformDescriptor(
                MeteorIdentity.of("host:test", "4.0.0"),
                PlatformType.STANDALONE,
                "test",
                "1"
            );
            var seen = new ArrayList<PlatformLifecycleEvent>();
            var sub = bus.subscribe(
                PlatformLifecycleEvent.class,
                NamespacedKey.parse("plugin:demo"),
                seen::add
            );
            var event = new PlatformLifecycleEvent(
                descriptor,
                PlatformState.STARTING,
                PlatformState.RUNNING,
                Instant.EPOCH
            );
            bus.publish(event);
            assertEquals(event, seen.getFirst());
            sub.close();
            bus.publish(event);
            assertEquals(1, seen.size());
            assertThrows(
                IllegalArgumentException.class,
                () -> new PlatformLifecycleEvent(
                    descriptor,
                    PlatformState.RUNNING,
                    PlatformState.RUNNING,
                    Instant.EPOCH
                )
            );
        }
    }
}
