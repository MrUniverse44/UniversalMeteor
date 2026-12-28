package me.blueslime.meteor.bukkit.viaversion;

import com.viaversion.viaversion.api.ViaAPI;
import com.viaversion.viaversion.api.protocol.version.ProtocolVersion;
import me.blueslime.meteor.minecraft.model.PlayerId;
import me.blueslime.meteor.minecraft.model.ClientProtocols;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Read-only ViaVersion API snapshots. Unknown injection/version != the server's own protocol. */
public final class ViaProtocols implements ClientProtocols {
    public record Protocol(
        int wireId,
        String name,
        String versionType,
        boolean snapshot
    ) {
        public Protocol {
            if (wireId < 0) {
                throw new IllegalArgumentException("Unknown protocol");
            }
            Objects.requireNonNull(name);
            Objects.requireNonNull(versionType);
        }
    }

    interface Port {
        int majorVersion();

        boolean injected(UUID player);

        Object connection(UUID player);

        ProtocolVersion protocol(UUID player);

        SortedSet<ProtocolVersion> supported();
    }

    private final AtomicReference<Port> active;

    public ViaProtocols(ViaAPI<?> api) {
        this(
            new Port() {
                private final ViaAPI<?> via = Objects.requireNonNull(api);

                public int majorVersion() {
                    return via.majorVersion();
                }

                public boolean injected(UUID id) {
                    return via.isInjected(id);
                }

                public Object connection(UUID id) {
                    return via.getConnection(id);
                }

                public ProtocolVersion protocol(UUID id) {
                    return via.getPlayerProtocolVersion(id);
                }

                public SortedSet<ProtocolVersion> supported() {
                    return via.getSupportedProtocolVersions();
                }
            }
        );
    }

    ViaProtocols(Port port) {
        if (Objects.requireNonNull(port).majorVersion() != 5) {
            throw new UnsupportedOperationException("ViaVersion major 5 required");
        }
        active = new AtomicReference<>(port);
    }

    public void retire() {
        active.set(null);
    }

    public boolean available() {
        return active.get() != null;
    }

    public Optional<Protocol> client(PlayerId player) {
        return clientId(Objects.requireNonNull(player).value());
    }

    public Optional<Protocol> clientId(UUID player) {
        Objects.requireNonNull(player);
        var api = active.get();
        if (api == null || !api.injected(player)) {
            return Optional.empty();
        }
        var connection = api.connection(player);
        if (connection == null) {
            return Optional.empty();
        }
        var protocol = api.protocol(player);
        if (active.get() != api || !api.injected(player) || api.connection(player) != connection) {
            return Optional.empty();
        }
        return wrap(protocol);
    }

    /** What Via currently advertises, not proof that the protocol paths or gameplay pass tests. */
    public Optional<List<Protocol>> supported() {
        var api = active.get();
        if (api == null) {
            return Optional.empty();
        }
        var snapshot = api.supported().stream().map(ViaProtocols::wrap).flatMap(Optional::stream).toList();
        return active.get() == api ? Optional.of(snapshot) : Optional.empty();
    }

    @Override
    public Optional<ClientProtocols.Version> version(PlayerId player) {
        return client(player).map(ViaProtocols::detached);
    }

    @Override
    public Optional<List<ClientProtocols.Version>> advertised() {
        return supported().map(values -> values.stream().map(ViaProtocols::detached).toList());
    }

    private static ClientProtocols.Version detached(Protocol value) {
        return new ClientProtocols.Version(
            value.wireId(),
            value.name(),
            value.versionType(),
            value.snapshot()
        );
    }

    private static Optional<Protocol> wrap(ProtocolVersion value) {
        if (value == null || !value.isKnown() || value.getOriginalVersion() < 0) {
            return Optional.empty();
        }
        return Optional.of(
            new Protocol(
                value.getOriginalVersion(),
                value.getName(),
                value.getVersionType().name(),
                value.isSnapshot()
            )
        );
    }
}
