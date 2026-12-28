package me.blueslime.meteor.minecraft.status.client;

import java.io.IOException;
import java.util.Objects;

/** Typed failure distinguishes TCP reachability from a successful Java status response. */
public final class StatusFailure extends IOException {
    public enum Phase {
        DNS,
        CONNECT,
        WRITE,
        READ,
        PROTOCOL
    }

    private final Phase phase;
    private final boolean timeout;

    public StatusFailure(Phase phase, boolean timeout, Throwable cause) {
        super(
            "Status "
                + phase.name().toLowerCase(java.util.Locale.ROOT)
                + (timeout ? " timed out" : " failed"),
            cause
        );
        this.phase = Objects.requireNonNull(phase);
        this.timeout = timeout;
    }

    public Phase phase() {
        return phase;
    }

    public boolean timedOut() {
        return timeout;
    }

    public boolean tcpReached() {
        return phase == Phase.WRITE || phase == Phase.READ || phase == Phase.PROTOCOL;
    }
}
