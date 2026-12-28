package me.blueslime.meteor.velocity.status;

import com.velocitypowered.api.proxy.ProxyServer;
import com.velocitypowered.api.proxy.server.ServerPing;
import com.velocitypowered.api.util.Favicon;
import com.velocitypowered.api.event.Subscribe;
import com.velocitypowered.api.event.proxy.ProxyPingEvent;
import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.*;
import me.blueslime.meteor.text.adventure.AdventureText;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import net.kyori.adventure.text.Component;
import java.util.*;

/**
 * Velocity ping uses prepared components, players and icon. Preserve native mod info and protocol
 * by default.
 */
public final class VelocityStatus implements AutoCloseable, StatusPublisher {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:velocity-status");

    public record Presentation(
        Component motd,
        ServerPing.Players players,
        Favicon icon
    ) {}

    private final ProxyServer proxy;
    private final Object plugin;
    private final boolean overrideProtocol;
    private final StatusRouter<Presentation> router;

    public VelocityStatus(ProxyServer proxy, Object plugin, boolean overrideProtocol) {
        this.proxy = Objects.requireNonNull(proxy);
        this.plugin = Objects.requireNonNull(plugin);
        this.overrideProtocol = overrideProtocol;
        router = new StatusRouter<>(
            s -> {
                var players = s.players()
                    .map(
                        p -> new ServerPing.Players(
                            p.online(),
                            p.max(),
                            p.sample().stream()
                                .map(
                                    a -> new ServerPing.SamplePlayer(
                                        a
                                            .name(),
                                        a.id().value()
                                    )
                                )
                                .toList()
                        )
                    )
                    .orElse(null);
                return new Presentation(
                    new AdventureText().render(s.description()),
                    players,
                    s.icon().isEmpty()
                        ? null
                        : Favicon.create(
                            StatusIcons.decode(s.icon().orElseThrow())
                        )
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
        return HostFeature.of(ID, ctx -> new Session(ctx));
    }

    public final class Session implements HostFeature.Session {
        private final HostContext ctx;
        private final PingGate gate = new PingGate();
        private boolean registered;
        private me.blueslime.meteor.container.api.RegistrationHandle<StatusPublisher> publisher;

        Session(HostContext ctx) {
            this.ctx = ctx;
        }

        public void start() {
            publisher = ctx.services().register(StatusPublisher.class, VelocityStatus.this);
            registered = true;
            proxy.getEventManager().register(plugin, this);
        }

        @Subscribe
        public void ping(ProxyPingEvent e) {
            gate.run(
                () -> {
                    var conn = e.getConnection();
                    var request = new StatusRequest(
                        conn.getVirtualHost()
                            .map(java.net.InetSocketAddress::getHostString)
                            .orElse(""),
                        OptionalInt.of(conn.getProtocolVersion().getProtocol()),
                        Optional.empty()
                    );
                    router.select(request).ifPresent(p -> apply(e, p, overrideProtocol));
                }
            );
        }

        public void quiesce() throws Exception {
            gate.seal();
            if (registered) {
                proxy.getEventManager().unregisterListener(plugin, this);
                registered = false;
            }
            if (!gate.drain(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Velocity ping callbacks outstanding");
            }
        }

        public void close() throws Exception {
            quiesce();
            VelocityStatus.this.close();
            if (publisher != null) {
                publisher.close();
            }
        }
    }

    static void apply(ProxyPingEvent e, PreparedStatus<Presentation> p, boolean overrideProtocol) {
        var s = p.snapshot();
        var v = s.version();
        var fields = s.fields();
        var n = p.nativePresentation();
        var old = e.getPing();
        var version = new ServerPing.Version(
            overrideProtocol && fields.protocol()
                ? v.protocol()
                : old.getVersion().getProtocol(),
            fields.versionName() ? v.name() : old.getVersion().getName()
        );
        e.setPing(
            new ServerPing(
                version,
                fields.players() == StatusFields.OptionalField.PRESERVE
                    ? old.getPlayers().orElse(null)
                    : n.players(),
                fields.description() ? n.motd() : old.getDescriptionComponent(),
                fields.icon() == StatusFields.OptionalField.PRESERVE
                    ? old.getFavicon().orElse(null)
                    : n.icon(),
                old.getModinfo().orElse(null)
            )
        );
    }

    public void close() {
        router.close();
    }
}
