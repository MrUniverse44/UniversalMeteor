package me.blueslime.meteor.platforms.api;

import me.blueslime.meteor.core.api.*;
import me.blueslime.meteor.platforms.api.scheduler.*;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PlatformApiTest {
    @Test
    void descriptorPreservesNativeVersion() {
        var descriptor = new PlatformDescriptor(
            MeteorIdentity.of("test:host", "4.0.0"),
            PlatformType.PAPER,
            "Paper",
            "1.21.11-R0.1-SNAPSHOT"
        );
        assertEquals("1.21.11-R0.1-SNAPSHOT", descriptor.hostVersion());
        assertEquals("hytale-backend", PlatformType.HYTALE_BACKEND.id());
        assertThrows(
            IllegalArgumentException.class,
            () -> new PlatformDescriptor(descriptor.identity(), PlatformType.PAPER, "", "1")
        );
    }

    @Test
    void capabilitiesTypedImmutableAndUnique() {
        var name = CapabilityKey.of("test:name", String.class);
        var number = CapabilityKey.of("test:number", Integer.class);
        var builder = PlatformCapabilities.builder().add(name, "platform");
        var frozen = builder.build();
        builder.add(number, 4);
        assertEquals("platform", frozen.require(name));
        assertTrue(frozen.find(number).isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> frozen.require(number));
        assertThrows(
            IllegalArgumentException.class,
            () -> builder.add(CapabilityKey.of("test:name", Integer.class), 2)
        );
        assertThrows(UnsupportedOperationException.class, () -> frozen.keys().clear());
    }

    @Test
    void targetsExplicitEvenAtNegativeCoordinates() {
        var region = ExecutionTarget.Region.fromBlock(
            NamespacedKey.parse("minecraft:overworld"),
            -1,
            -17
        );
        assertEquals(-1, region.chunkX());
        assertEquals(-2, region.chunkZ());
        assertEquals(ExecutionTarget.Kind.ENTITY, ExecutionTarget.entity(UUID.randomUUID()).kind());
        assertNotEquals(ExecutionTarget.global(), ExecutionTarget.async());
    }

    @Test
    void timeUnitsNeverImplicitlyConverted() {
        assertNotEquals(ScheduleDelay.wallTime(Duration.ofMillis(50)), ScheduleDelay.ticks(1));
        assertThrows(IllegalArgumentException.class, () -> ScheduleDelay.ticks(-1));
        assertThrows(
            IllegalArgumentException.class,
            () -> ScheduleDelay.wallTime(Duration.ofNanos(-1))
        );
        assertTrue(ScheduleDelay.immediate().isZero());
        assertFalse(ScheduleDelay.ticks(5).isZero());
    }
}
