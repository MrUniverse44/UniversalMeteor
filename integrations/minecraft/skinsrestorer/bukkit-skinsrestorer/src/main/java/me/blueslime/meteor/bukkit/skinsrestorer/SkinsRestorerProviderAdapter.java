package me.blueslime.meteor.bukkit.skinsrestorer;

import me.blueslime.meteor.minecraft.skins.api.*;
import me.blueslime.meteor.minecraft.skins.codec.SkinPropertyCodec;
import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.platforms.runtime.host.*;
import net.skinsrestorer.api.SkinsRestorer;
import net.skinsrestorer.api.SkinsRestorerProvider;
import net.skinsrestorer.api.property.SkinProperty;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.event.*;
import org.bukkit.event.server.PluginDisableEvent;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.TimeUnit;
import java.time.Duration;
import java.util.function.BooleanSupplier;

/**
 * Optional provider for installed SkinsRestorer 15. No global loading, no native access on lookup
 * workers.
 */
public final class SkinsRestorerProviderAdapter implements SkinProvider {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:skinsrestorer");

    public record Identifier(
        String id,
        String type,
        Optional<String> variant
    ) {}

    private final AtomicReference<SkinsRestorer> active;
    private int inFlight;

    public SkinsRestorerProviderAdapter(SkinsRestorer api) {
        active = new AtomicReference<>(Objects.requireNonNull(api));
    }

    public static Optional<SkinsRestorerProviderAdapter> installed(Plugin owner) {
        return owner.getServer().getPluginManager().isPluginEnabled("SkinsRestorer")
            ? Optional.of(new SkinsRestorerProviderAdapter(SkinsRestorerProvider.get()))
            : Optional.empty();
    }

    public boolean available() {
        return active.get() != null;
    }

    public synchronized void retire() {
        active.set(null);
    }

    private synchronized SkinsRestorer begin() {
        var api = active.get();
        if (api == null) {
            throw new IllegalStateException("SkinsRestorer provider retired");
        }
        inFlight++;
        return api;
    }

    private synchronized void end() {
        inFlight--;
        notifyAll();
    }

    public synchronized boolean awaitIdle(Duration timeout) throws InterruptedException {
        long start = System.nanoTime(), ns = timeout.toNanos();
        while (inFlight > 0) {
            long remaining = ns - (System.nanoTime() - start);
            if (remaining <= 0) {
                return false;
            }
            TimeUnit.NANOSECONDS.timedWait(this, remaining);
        }
        return true;
    }

    private void revalidate(SkinsRestorer api) {
        if (active.get() != api) {
            throw new IllegalStateException("SkinsRestorer provider retired during request");
        }
    }

    @Override
    public Optional<SkinTexture> find(SkinRequest request) throws Exception {
        Objects.requireNonNull(request);
        if (request instanceof SkinRequest.Texture t) {
            return Optional.of(t.value());
        }
        var api = begin();
        try {
            Optional<SkinProperty> property = switch (request) {
            case SkinRequest.PlayerId id ->
                api.getPlayerStorage().getSkinOfPlayer(id.id());
            case SkinRequest.PlayerName name ->
                api.getSkinStorage()
                    .getPlayerSkin(name.name(), false)
                    .map(p -> p.getSkinProperty());
            case SkinRequest.Texture ignored -> throw new AssertionError();
            };
            revalidate(api);
            return property.map(
                p -> SkinPropertyCodec.decode(
                    new SkinTexture.Property(
                        p.getValue(),
                        Optional.ofNullable(p.getSignature())
                    )
                )
            );
        } finally {
            end();
        }
    }

    /** Same detached identifier lookup as the former SkinUtil. Call only in an owned I/O scope. */
    public Optional<Identifier> identifier(UUID player) {
        var api = begin();
        try {
            var id = api.getPlayerStorage().getSkinIdOfPlayer(Objects.requireNonNull(player));
            revalidate(api);
            return id.map(
                value -> new Identifier(
                    value.getIdentifier(),
                    value.getSkinType().name(),
                    Optional.ofNullable(value.getSkinVariant()).map(Enum::name)
                )
            );
        } finally {
            end();
        }
    }

    /**
     * Explicitly apply a previously resolved texture property with a supplied signature on the
     * verified native caller. No cryptographic verification here. Caller must trust the property
     * source. Does not update persistent mappings. Folia needs a compatible SkinsRestorer build.
     */
    public void applyWithSignature(Player player, SkinTexture texture, BooleanSupplier ownsPlayer) {
        Objects.requireNonNull(player);
        Objects.requireNonNull(texture);
        Objects.requireNonNull(ownsPlayer);
        if (!ownsPlayer.getAsBoolean() || !player.isOnline()) {
            throw new IllegalStateException("Player ownership required");
        }
        var property = texture.property()
            .orElseThrow(
                () -> new IllegalArgumentException(
                    "Signed texture property required"
                )
            );
        var signature = property.signature()
            .orElseThrow(
                () -> new IllegalArgumentException(
                    "Signed texture property required"
                )
            );
        if (!SkinPropertyCodec.decode(property).url().equals(texture.url())) {
            throw new IllegalArgumentException("Texture property does not match URL");
        }
        var api = begin();
        try {
            var applier = api.getSkinApplier(Player.class);
            revalidate(api);
            applier.applySkin(player, SkinProperty.of(property.value(), signature));
        } finally {
            end();
        }
    }

    /** Explicit feature. Consumer declares softdepend SkinsRestorer and chooses this provider. */
    public static HostFeature feature(Plugin plugin) {
        Objects.requireNonNull(plugin);
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                SkinsRestorerProviderAdapter provider;
                Listener listener;
                RegistrationHandle<SkinsRestorerProviderAdapter> concrete;
                RegistrationHandle<SkinProvider> named;

                public void start() {
                    var manager = plugin.getServer().getPluginManager();
                    Plugin dependency = manager.getPlugin("SkinsRestorer");
                    if (dependency == null || !dependency.isEnabled()) {
                        throw new IllegalStateException("SkinsRestorer is not enabled");
                    }
                    provider = new SkinsRestorerProviderAdapter(
                        SkinsRestorerProvider.get()
                    );
                    listener = new Listener() {
                        @EventHandler
                        public void disabled(PluginDisableEvent e) {
                            if (e.getPlugin() == dependency) {
                                provider.retire();
                            }
                        }
                    };
                    manager.registerEvents(listener, plugin);
                    concrete = ctx.services()
                        .register(
                            SkinsRestorerProviderAdapter.class,
                            provider
                        );
                    named = ctx.services()
                        .register(
                            SkinProvider.class,
                            "skinsrestorer",
                            provider
                        );
                }

                public void quiesce() throws InterruptedException {
                    if (provider != null) {
                        provider.retire();
                        if (!provider.awaitIdle(ctx.options().drainTimeout())) {
                            throw new IllegalStateException(
                                "SkinsRestorer callbacks outstanding"
                            );
                        }
                    }
                }

                public void close() throws InterruptedException {
                    quiesce();
                    if (listener != null) {
                        HandlerList.unregisterAll(listener);
                    }
                    if (named != null) {
                        named.close();
                    }
                    if (concrete != null) {
                        concrete.close();
                    }
                }
            }
        );
    }
}
