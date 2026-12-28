package me.blueslime.meteor.bungeecord.status;

import me.blueslime.meteor.minecraft.status.api.*;
import me.blueslime.meteor.minecraft.status.runtime.*;
import me.blueslime.meteor.text.bungeecord.BungeeText;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import net.md_5.bungee.api.*;
import net.md_5.bungee.api.chat.*;
import net.md_5.bungee.api.event.ProxyPingEvent;
import net.md_5.bungee.api.plugin.*;
import net.md_5.bungee.event.EventHandler;
import java.util.*;

public final class BungeeStatus implements StatusPublisher, AutoCloseable {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bungee-status");

    record Presentation(
        BaseComponent template,
        Favicon icon
    ) {}

    private final Plugin plugin;
    private final boolean overrideProtocol;
    private final StatusRouter<Presentation> router;

    public BungeeStatus(Plugin plugin, boolean overrideProtocol) {
        this.plugin = plugin;
        this.overrideProtocol = overrideProtocol;
        router = new StatusRouter<>(
            s -> {
                var text = new TextComponent();
                for (var part : new BungeeText().render(s.description())) {
                    text.addExtra(part);
                }
                return new Presentation(
                    text,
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

    public boolean publish(StatusRules r) throws Exception {
        return router.replace(r);
    }

    public HostFeature feature() {
        return HostFeature.of(ID, ctx -> new Session(ctx));
    }

    public final class Session implements HostFeature.Session, Listener {
        final HostContext ctx;
        final PingGate gate = new PingGate();
        me.blueslime.meteor.container.api.RegistrationHandle<StatusPublisher> registration;

        Session(HostContext ctx) {
            this.ctx = ctx;
        }

        public void start() {
            registration = ctx.services().register(StatusPublisher.class, BungeeStatus.this);
            plugin.getProxy().getPluginManager().registerListener(plugin, this);
        }

        @EventHandler
        public void ping(ProxyPingEvent e) {
            gate.run(
                () -> {
                    var c = e.getConnection();
                    var request = new StatusRequest(
                        c.getVirtualHost() == null
                            ? ""
                            : c.getVirtualHost().getHostString(),
                        OptionalInt.of(c.getVersion()),
                        Optional.empty()
                    );
                    router.select(request)
                        .ifPresent(p -> apply(e.getResponse(), p, overrideProtocol));
                }
            );
        }

        public void quiesce() throws Exception {
            gate.seal();
            plugin.getProxy().getPluginManager().unregisterListener(this);
            if (!gate.drain(ctx.options().drainTimeout())) {
                throw new IllegalStateException("Bungee ping callbacks outstanding");
            }
        }

        public void close() throws Exception {
            quiesce();
            BungeeStatus.this.close();
            if (registration != null) {
                registration.close();
            }
        }
    }

    static void apply(ServerPing ping, PreparedStatus<Presentation> p, boolean override) {
        var s = p.snapshot();
        var n = p.nativePresentation();
        var fields = s.fields();
        if (fields.description()) {
            ping.setDescriptionComponent(n.template().duplicate());
        }
        if (fields.icon() != StatusFields.OptionalField.PRESERVE) {
            ping.setFavicon(n.icon());
        }
        var nativeProtocol = ping.getVersion();
        ping.setVersion(
            new ServerPing.Protocol(
                fields.versionName() ? s.version().name() : nativeProtocol.getName(),
                override && fields.protocol()
                    ? s.version().protocol()
                    : nativeProtocol.getProtocol()
            )
        );
        if (fields.players() != StatusFields.OptionalField.PRESERVE) {
            ping.setPlayers(
                s.players()
                    .map(
                        players -> new ServerPing.Players(
                            players.max(),
                            players.online(),
                            players.sample().stream()
                                .map(
                                    x -> new ServerPing.PlayerInfo(
                                        x.name(),
                                        x.id().value()
                                    )
                                )
                                .toArray(ServerPing.PlayerInfo[]::new)
                        )
                    )
                    .orElse(null)
            );
        }
    }

    public void close() {
        router.close();
    }
}
