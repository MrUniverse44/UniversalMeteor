package me.blueslime.meteor.paper.status;

import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.*;
import me.blueslime.meteor.text.adventure.AdventureText;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent;
import com.destroystokyo.paper.event.server.PaperServerListPingEvent.ListedPlayerInfo;
import net.kyori.adventure.text.Component;
import org.bukkit.event.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.CachedServerIcon;
import java.util.*;

/** Paper enhanced status. Preserve protocol by default. Explicit override is presentation only. */
public final class PaperStatus implements AutoCloseable, StatusPublisher {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:paper-status");

    public record Presentation(
        Component motd,
        List<ListedPlayerInfo> sample,
        Optional<CachedServerIcon> icon
    ) {}

    private final Plugin plugin;
    private final boolean overrideProtocol;
    private final StatusRouter<Presentation> router;

    public PaperStatus(Plugin plugin, boolean overrideProtocol) {
        this(plugin, overrideProtocol, () -> plugin.getServer().isPrimaryThread());
    }

    public PaperStatus(
        Plugin plugin,
        boolean overrideProtocol,
        java.util.function.BooleanSupplier affinity
    ) {
        this.plugin = Objects.requireNonNull(plugin);
        this.overrideProtocol = overrideProtocol;
        router = new StatusRouter<>(
            s -> {
                if (!affinity.getAsBoolean()) {
                    throw new IllegalStateException(
                        "Prepare Paper icon on declared affinity"
                    );
                }
                var icon = s.icon().isEmpty()
                    ? Optional.<CachedServerIcon>empty()
                    : Optional.of(
                        plugin.getServer()
                            .loadServerIcon(
                                StatusIcons.decode(
                                    s.icon()
                                        .orElseThrow()
                                )
                            )
                    );
                var sample = s.players()
                    .map(
                        p -> p.sample().stream()
                            .map(
                                a -> new ListedPlayerInfo(
                                    a
                                        .name(),
                                    a.id().value()
                                )
                            )
                            .toList()
                    )
                    .orElse(List.of());
                return new Presentation(
                    new AdventureText().render(s.description()),
                    sample,
                    icon
                );
            }
        );
    }

    @Override
    public StatusCapabilities capabilities() {
        var fields = EnumSet.of(
            StatusCapabilities.Field.DESCRIPTION,
            StatusCapabilities.Field.VERSION_NAME,
            StatusCapabilities.Field.ONLINE,
            StatusCapabilities.Field.MAX,
            StatusCapabilities.Field.SAMPLE,
            StatusCapabilities.Field.ICON
        );
        if (overrideProtocol) {
            fields.add(StatusCapabilities.Field.VERSION_PROTOCOL);
        }
        return new StatusCapabilities(
            fields,
            Set.of(
                StatusCapabilities.RequestField.HOST,
                StatusCapabilities.RequestField.PROTOCOL
            ),
            StatusCapabilities.MissingFieldPolicy.HIDE_OR_REMOVE,
            StatusCapabilities.MissingFieldPolicy.HIDE_OR_REMOVE,
            true
        );
    }

    public boolean publish(StatusRules rules) throws Exception {
        return router.replace(rules);
    }

    public HostFeature feature() {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                final PingGate gate = new PingGate();
                me.blueslime.meteor.container.api.RegistrationHandle<StatusPublisher> publisher;
                final Listener listener = new Listener() {
                    @EventHandler(
                        priority = EventPriority.HIGH,
                        ignoreCancelled = true
                    )
                    public void ping(PaperServerListPingEvent e) {
                        gate.run(
                            () -> {
                                var client = e.getClient();
                                var address = client.getVirtualHost();
                                var request = new StatusRequest(
                                    address == null
                                        ? ""
                                        : address
                                            .getHostString(),
                                    OptionalInt.of(
                                        client
                                            .getProtocolVersion()
                                    ),
                                    Optional.empty()
                                );
                                router.select(request)
                                    .ifPresent(
                                        p -> apply(
                                            e,
                                            p,
                                            overrideProtocol
                                        )
                                    );
                            }
                        );
                    }
                };

                public void start() {
                    publisher = ctx.services()
                        .register(StatusPublisher.class, PaperStatus.this);
                    plugin.getServer()
                        .getPluginManager()
                        .registerEvents(listener, plugin);
                }

                public void quiesce() throws Exception {
                    gate.seal();
                    HandlerList.unregisterAll(listener);
                    if (!gate.drain(ctx.options().drainTimeout())) {
                        throw new IllegalStateException(
                            "Paper ping callbacks outstanding"
                        );
                    }
                }

                public void close() throws Exception {
                    quiesce();
                    PaperStatus.this.close();
                    if (publisher != null) {
                        publisher.close();
                    }
                }
            }
        );
    }

    static void apply(
        PaperServerListPingEvent e,
        PreparedStatus<Presentation> p,
        boolean overrideProtocol
    ) {
        var s = p.snapshot();
        var n = p.nativePresentation();
        if (s.fields().description()) {
            e.motd(n.motd());
        }
        if (s.fields().versionName()) {
            e.setVersion(s.version().name());
        }
        if (overrideProtocol && s.fields().protocol()) {
            e.setProtocolVersion(s.version().protocol());
        }
        if (s.fields().players() != StatusFields.OptionalField.PRESERVE
            && s.players().isPresent()) {
            var players = s.players().orElseThrow();
            e.setHidePlayers(false);
            e.setNumPlayers(players.online());
            e.setMaxPlayers(players.max());
            e.getListedPlayers().clear();
            e.getListedPlayers().addAll(n.sample());
        } else if (s.fields().players() != StatusFields.OptionalField.PRESERVE) {
            e.setHidePlayers(true);
        }
        if (s.fields().icon() != StatusFields.OptionalField.PRESERVE) {
            e.setServerIcon(n.icon().orElse(null));
        }
    }

    public void close() {
        router.close();
    }
}
