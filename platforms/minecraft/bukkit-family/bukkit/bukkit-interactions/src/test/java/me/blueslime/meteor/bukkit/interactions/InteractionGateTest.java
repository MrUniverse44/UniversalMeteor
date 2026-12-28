package me.blueslime.meteor.bukkit.interactions;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class InteractionGateTest {
    @Test
    void deniedAirRequiresExplicitPolicyAndExactSlot() {
        assertFalse(
            InteractionGate.allowCustom(
                true,
                true,
                true,
                true,
                InteractionGate.AirCancellation.DENY
            )
        );
        assertTrue(
            InteractionGate.allowCustom(
                true,
                true,
                true,
                true,
                InteractionGate.AirCancellation.ALLOW_AIR_CUSTOM_ACTION
            )
        );
        assertFalse(
            InteractionGate.allowCustom(
                true,
                false,
                true,
                true,
                InteractionGate.AirCancellation.ALLOW_AIR_CUSTOM_ACTION
            )
        );
        assertFalse(
            InteractionGate.allowCustom(
                false,
                true,
                true,
                true,
                InteractionGate.AirCancellation.ALLOW_AIR_CUSTOM_ACTION
            )
        );
    }

    @Test
    void cannotOverrideCancelledBlockEvenWithAirPolicy() {
        assertFalse(
            InteractionGate.allowCustom(
                true,
                true,
                true,
                false,
                InteractionGate.AirCancellation.ALLOW_AIR_CUSTOM_ACTION
            )
        );
        assertTrue(
            InteractionGate.allowCustom(
                true,
                true,
                false,
                false,
                InteractionGate.AirCancellation.DENY
            )
        );
    }
}
