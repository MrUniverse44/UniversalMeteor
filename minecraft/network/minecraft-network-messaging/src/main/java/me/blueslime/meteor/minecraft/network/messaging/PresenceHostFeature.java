package me.blueslime.meteor.minecraft.network.messaging;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.messaging.api.*;
import me.blueslime.meteor.messaging.runtime.*;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.platforms.runtime.host.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * Optional native-host composition. No broker is contacted until an explicitly configured feature
 * starts.
 */
public final class PresenceHostFeature {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:distributed-presence");

    @FunctionalInterface
    public interface TransportFactory {
        MessageTransport create() throws Exception;
    }

    private PresenceHostFeature() {}

    public static HostFeature feature(
        NamespacedKey node,
        TransportFactory transport,
        MessagingLimits limits,
        Predicate<NamespacedKey> trusted,
        PresenceHeartbeat.Role role,
        Optional<ServerId> localBackend,
        PresenceDirectory directory,
        Duration interval,
        Duration lease,
        boolean gracefulDeparture,
        NamespacedKey... dependencies
    ) {
        return create(
            node,
            transport,
            limits,
            trusted,
            role,
            localBackend,
            directory,
            interval,
            lease,
            gracefulDeparture,
            Optional.empty(),
            dependencies
        );
    }

    public static HostFeature fencedFeature(
        NamespacedKey node,
        TransportFactory transport,
        MessagingLimits limits,
        Predicate<NamespacedKey> trusted,
        PresenceHeartbeat.Role role,
        Optional<ServerId> localBackend,
        PresenceDirectory directory,
        Duration interval,
        Duration lease,
        boolean gracefulDeparture,
        PresenceEpochAuthority authority,
        NamespacedKey... dependencies
    ) {
        return create(
            node,
            transport,
            limits,
            trusted,
            role,
            localBackend,
            directory,
            interval,
            lease,
            gracefulDeparture,
            Optional.of(authority),
            dependencies
        );
    }

    private static HostFeature create(
        NamespacedKey node,
        TransportFactory transport,
        MessagingLimits limits,
        Predicate<NamespacedKey> trusted,
        PresenceHeartbeat.Role role,
        Optional<ServerId> localBackend,
        PresenceDirectory directory,
        Duration interval,
        Duration lease,
        boolean gracefulDeparture,
        Optional<PresenceEpochAuthority> authority,
        NamespacedKey... dependencies
    ) {
        Objects.requireNonNull(transport);
        Objects.requireNonNull(directory);
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                MessagingRuntime bus;
                DistributedPresence presence;
                RegistrationHandle<MessagingService> messagingRegistration;
                RegistrationHandle<DistributedPresence> directoryRegistration;
                boolean retired;

                public void start() throws Exception {
                    var players = ctx.services().require(PlayerDirectory.class);
                    var backends = ctx.services().find(BackendDirectory.class);
                    bus = MessagingRuntime.openConfigured(
                        node,
                        transport.create(),
                        limits,
                        Clock.systemUTC(),
                        trusted,
                        e -> ctx.logger().error("Messaging diagnostic", e),
                        configured -> presence = authority.isPresent()
                            ? new DistributedPresence(
                                configured,
                                ctx.timers(),
                                directory,
                                players,
                                backends,
                                role,
                                localBackend,
                                interval,
                                lease,
                                authority
                                    .orElseThrow()
                            )
                            : new DistributedPresence(
                                configured,
                                ctx.timers(),
                                directory,
                                players,
                                backends,
                                role,
                                localBackend,
                                interval,
                                lease
                            )
                    );
                    messagingRegistration = ctx.services().register(MessagingService.class, bus);
                    directoryRegistration = ctx.services()
                        .register(DistributedPresence.class, presence);
                }

                public void quiesce() throws Exception {
                    if (retired) {
                        return;
                    }
                    if (presence != null) {
                        if (gracefulDeparture) {
                            try {
                                presence.withdraw()
                                    .toCompletableFuture()
                                    .get(
                                        ctx.options().drainTimeout().toNanos(),
                                        TimeUnit.NANOSECONDS
                                    );
                            } catch (Exception e) {
                                ctx.logger()
                                    .error(
                                        "Graceful departure not confirmed; remote leases will expire",
                                        e
                                    );
                            }
                        }
                        presence.close();
                    }
                    if (bus != null) {
                        bus.close();
                    }
                    retired = true;
                }

                public void close() throws Exception {
                    quiesce();
                    if (directoryRegistration != null) {
                        directoryRegistration.close();
                    }
                    if (messagingRegistration != null) {
                        messagingRegistration.close();
                    }
                }
            },
            dependencies
        );
    }
}
