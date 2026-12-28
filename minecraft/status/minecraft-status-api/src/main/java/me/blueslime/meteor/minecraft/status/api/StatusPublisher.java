package me.blueslime.meteor.minecraft.status.api;

/** Compile/prepare and atomically publish a rules generation on the adapter's required affinity. */
@FunctionalInterface
public interface StatusPublisher {
    boolean publish(StatusRules rules) throws Exception;

    /**
     * Implementations may advertise native limitations without having to fake unsupported fields.
     */
    default StatusCapabilities capabilities() {
        return StatusCapabilities.unreported();
    }
}
