package me.blueslime.meteor.minecraft.transfer.api;

import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import java.util.*;

public record TransferRequest(
    PlayerId player,
    Target target,
    Optional<UUID> expectedSession,
    UUID requestId
) {
    public sealed interface Target permits Backend, Direct {}

    public record Backend(
        ServerId server
    ) implements Target {
        public Backend {
            Objects.requireNonNull(server);
        }
    }

    public record Direct(
        ServerEndpoint endpoint
    ) implements Target {
        public Direct {
            Objects.requireNonNull(endpoint);
        }
    }

    public TransferRequest(PlayerId player, Target target) {
        this(player, target, Optional.empty(), UUID.randomUUID());
    }

    public TransferRequest(PlayerId player, Target target, Optional<UUID> expectedSession) {
        this(player, target, expectedSession, UUID.randomUUID());
    }

    public TransferRequest {
        Objects.requireNonNull(player);
        Objects.requireNonNull(target);
        Objects.requireNonNull(expectedSession);
        Objects.requireNonNull(requestId);
    }

    public TransferRequest forSession(UUID session) {
        return new TransferRequest(player, target, Optional.of(session), requestId);
    }

    /** A fenced request must not be applied to a reconnect/replacement session. */
    public boolean matchesSession(Optional<UUID> actual) {
        return expectedSession.isEmpty() || expectedSession.equals(Objects.requireNonNull(actual));
    }
}
