package me.blueslime.meteor.minecraft.network.host;

import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.ServerId;
import me.blueslime.meteor.minecraft.network.api.BackendDirectory;
import me.blueslime.meteor.minecraft.network.runtime.LocalNetwork;
import me.blueslime.meteor.minecraft.status.api.ServerEndpoint;
import me.blueslime.meteor.platforms.runtime.host.HostFeature;
import java.util.*;

/** Backend-neutral configured directory. Starting it performs no socket IO. */
public final class ConfiguredNetwork {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:configured-network");

    public record Endpoint(
        ServerId id,
        String name,
        ServerEndpoint endpoint
    ) {
        public Endpoint {
            Objects.requireNonNull(id);
            Objects.requireNonNull(endpoint);
            if (Objects.requireNonNull(name).isBlank()) {
                throw new IllegalArgumentException("Blank backend name");
            }
        }
    }

    private ConfiguredNetwork() {}

    public static HostFeature feature(Collection<Endpoint> endpoints, int capacity) {
        var initial = List.copyOf(endpoints);
        var ids = new HashSet<ServerId>();
        if (capacity < 1 || initial.size() > capacity) {
            throw new IllegalArgumentException("Configured backend capacity");
        }
        for (var endpoint : initial) {
            if (!ids.add(endpoint.id())) {
                throw new IllegalArgumentException(
                    "Duplicate configured backend: " + endpoint.id()
                );
            }
        }
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final LocalNetwork directory = new LocalNetwork(ctx.events(), capacity);
                RegistrationHandle<BackendDirectory> read;
                RegistrationHandle<BackendDirectory.Mutable> mutable;

                public void start() {
                    for (var entry : initial) {
                        directory.register(
                            new BackendDirectory.Backend(
                                entry.id(),
                                entry.name(),
                                entry.endpoint(),
                                UUID.randomUUID()
                            )
                        );
                    }
                    read = ctx.services().register(BackendDirectory.class, directory);
                    mutable = ctx.services()
                        .register(
                            BackendDirectory.Mutable.class,
                            directory
                        );
                }

                public void quiesce() {
                    directory.close();
                }

                public void close() {
                    quiesce();
                    if (mutable != null) {
                        mutable.close();
                    }
                    if (read != null) {
                        read.close();
                    }
                }
            }
        );
    }
}
