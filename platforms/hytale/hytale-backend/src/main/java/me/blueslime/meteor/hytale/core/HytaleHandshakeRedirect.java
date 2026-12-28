package me.blueslime.meteor.hytale.core;

import com.hypixel.hytale.event.EventPriority;
import com.hypixel.hytale.registry.Registration;
import com.hypixel.hytale.server.core.event.events.player.PlayerSetupConnectEvent;
import com.hypixel.hytale.server.core.plugin.PluginBase;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import java.util.*;
import java.util.function.Function;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Opt-in redirect policy, using the official native handshake API without exposing credentials or
 * bytes.
 */
public final class HytaleHandshakeRedirect {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:hytale-handshake-redirect");

    private HytaleHandshakeRedirect() {}

    /**
     * Policy runs on handshake callback. It must be nonblocking and return only allowlisted
     * destinations.
     */
    public static HostFeature feature(
        PluginBase plugin,
        Set<HytaleWorldAccess.Endpoint> allowlist,
        Function<HytalePresence.ConnectionAttempt, Optional<HytaleWorldAccess.Endpoint>> policy
    ) {
        var allowed = Set.copyOf(allowlist);
        Objects.requireNonNull(policy);
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                private final ReentrantReadWriteLock gate = new ReentrantReadWriteLock();
                private volatile boolean active;
                private Registration registration;

                public void start() {
                    active = true;
                    registration = plugin.getEventRegistry()
                        .register(
                            EventPriority.NORMAL,
                            PlayerSetupConnectEvent.class,
                            event -> {
                                gate.readLock().lock();
                                try {
                                    if (!active
                                        || event.isCancelled()
                                        || event
                                            .isReferralConnection()) {
                                        return;
                                    }
                                    var target = Objects.requireNonNull(
                                        policy.apply(
                                            new HytalePresence.ConnectionAttempt(
                                                event
                                                    .getUuid(),
                                                event
                                                    .getUsername(),
                                                false
                                            )
                                        )
                                    );
                                    if (target.isEmpty()) {
                                        return;
                                    }
                                    if (!allowed.contains(
                                        target.get()
                                    )) {
                                        throw new SecurityException(
                                            "Handshake redirect endpoint not allowlisted"
                                        );
                                    }
                                    event.referToServer(
                                        target.get().host(),
                                        target.get().port()
                                    );
                                } catch (RuntimeException failure) {
                                    ctx.logger()
                                        .warn(
                                            "Hytale redirect not applied",
                                            failure
                                        );
                                } finally {
                                    gate.readLock().unlock();
                                }
                            }
                        );
                }

                public void quiesce() {
                    active = false;
                    if (registration != null && registration.isRegistered()) {
                        registration.unregister();
                    }
                    try {
                        if (!gate.writeLock()
                            .tryLock(
                                ctx.options().drainTimeout().toNanos(),
                                TimeUnit.NANOSECONDS
                            )) {
                            throw new IllegalStateException(
                                "Hytale handshake policy still active"
                            );
                        }
                        gate.writeLock().unlock();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(
                            "Handshake redirect retirement interrupted",
                            ex
                        );
                    }
                }

                public void close() {
                    quiesce();
                }
            }
        );
    }
}
