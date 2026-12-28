package me.blueslime.meteor.bukkit.status;

import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.*;
import me.blueslime.meteor.text.legacy.LegacyText;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.event.*;
import org.bukkit.event.server.ServerListPingEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.CachedServerIcon;
import java.util.*;

/**
 * Classic Bukkit capabilities: MOTD, max and optional icon. Cannot claim online
 * count/sample/version override.
 */
public final class BukkitStatus implements AutoCloseable, StatusPublisher {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-status");

    public record Presentation(
        String motd,
        OptionalInt max,
        Optional<CachedServerIcon> icon
    ) {}

    private final Plugin plugin;
    private final StatusRouter<Presentation> router;

    public BukkitStatus(Plugin plugin, boolean rgb) {
        this.plugin = Objects.requireNonNull(plugin);
        router = new StatusRouter<>(
            s -> {
                s.fields().validate(capabilities());
                if (!plugin.getServer().isPrimaryThread()) {
                    throw new IllegalStateException(
                        "Prepare Bukkit icon on the primary thread"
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
                return new Presentation(
                    new LegacyText(rgb).render(s.description()),
                    s.players().isPresent()
                        ? OptionalInt.of(s.players().orElseThrow().max())
                        : OptionalInt.empty(),
                    icon
                );
            }
        );
    }

    @Override
    public StatusCapabilities capabilities() {
        var fields = EnumSet.of(
            StatusCapabilities.Field.DESCRIPTION,
            StatusCapabilities.Field.MAX,
            StatusCapabilities.Field.ICON
        );
        return new StatusCapabilities(
            fields,
            Set.of(StatusCapabilities.RequestField.HOST),
            StatusCapabilities.MissingFieldPolicy.PRESERVE_NATIVE,
            StatusCapabilities.MissingFieldPolicy.PRESERVE_NATIVE,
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
                    @EventHandler(priority = EventPriority.HIGH)
                    public void ping(ServerListPingEvent event) {
                        gate.run(
                            () -> router.select(
                                new StatusRequest(
                                    StatusRequest
                                        .handshakeHost(
                                            event
                                                .getHostname()
                                        ),
                                    OptionalInt
                                        .empty(),
                                    Optional
                                        .empty()
                                )
                            )
                                .ifPresent(
                                    p -> {
                                        var n = p
                                            .nativePresentation();
                                        if (p.snapshot()
                                            .fields()
                                            .description()) {
                                            event.setMotd(
                                                n
                                                    .motd()
                                            );
                                        }
                                        n.max()
                                            .ifPresent(
                                                event::setMaxPlayers
                                            );
                                        n.icon()
                                            .ifPresent(
                                                event::setServerIcon
                                            );
                                    }
                                )
                        );
                    }
                };

                public void start() {
                    publisher = ctx.services()
                        .register(StatusPublisher.class, BukkitStatus.this);
                    plugin.getServer()
                        .getPluginManager()
                        .registerEvents(listener, plugin);
                }

                public void quiesce() throws Exception {
                    gate.seal();
                    HandlerList.unregisterAll(listener);
                    if (!gate.drain(ctx.options().drainTimeout())) {
                        throw new IllegalStateException(
                            "Bukkit ping callbacks outstanding"
                        );
                    }
                }

                public void close() throws Exception {
                    quiesce();
                    BukkitStatus.this.close();
                    if (publisher != null) {
                        publisher.close();
                    }
                }
            }
        );
    }

    public void close() {
        router.close();
    }
}
