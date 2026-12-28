package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.server.core.universe.PlayerRef;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.api.scheduler.*;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.util.*;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/** Session-specific world-affine native message/referral operations with neutral async results. */
public final class HytalePlayerOperations implements HostFeature.Session {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:hytale-player-operations");
    private final HostContext context;
    private final HytalePresence presence;
    private final HytaleWorldAccess worlds;
    private final SchedulerScope tasks;
    private RegistrationHandle<HytalePlayerOperations> registration;
    private volatile boolean active;

    private HytalePlayerOperations(HostContext context) {
        this.context = context;
        presence = context.services().find(HytalePresence.class).orElseThrow();
        worlds = context.platform().capability(HytaleCore.WORLDS).orElseThrow();
        tasks = context.scheduler().openScope(ID);
    }

    public static HostFeature feature() {
        return HostFeature.of(
            ID,
            HytalePlayerOperations::new,
            HytaleCore.WORLDS_ID,
            HytalePresence.ID
        );
    }

    public CompletionStage<Boolean> message(UUID id, UUID session, String message) {
        Objects.requireNonNull(message);
        if (message.length() > 4096) {
            throw new IllegalArgumentException("Message too long");
        }
        return perform(
            id,
            session,
            player -> worlds.messageExact(player.getWorldUuid(), player, message)
        );
    }

    public CompletionStage<Boolean> refer(
        UUID id,
        UUID session,
        HytaleWorldAccess.Endpoint destination
    ) {
        Objects.requireNonNull(destination);
        return perform(
            id,
            session,
            player -> worlds.referExact(player.getWorldUuid(), player, destination)
        );
    }

    private CompletionStage<Boolean> perform(
        UUID id,
        UUID session,
        Function<PlayerRef, Boolean> operation
    ) {
        Objects.requireNonNull(id);
        Objects.requireNonNull(session);
        if (!active) {
            throw new IllegalStateException("Hytale player operations inactive");
        }
        return tasks.submit(
            ExecutionTarget.entity(id),
            ignored -> {
                if (!active) {
                    return false;
                }
                return presence.current(id, session)
                    .filter(player -> player.getWorldUuid() != null)
                    .map(operation)
                    .orElse(false);
            }
        )
            .result();
    }

    public void start() {
        registration = context.services().register(HytalePlayerOperations.class, this);
        active = true;
    }

    public void quiesce() {
        active = false;
        tasks.close();
    }

    public void close() {
        quiesce();
        if (registration != null) {
            registration.close();
        }
    }
}
