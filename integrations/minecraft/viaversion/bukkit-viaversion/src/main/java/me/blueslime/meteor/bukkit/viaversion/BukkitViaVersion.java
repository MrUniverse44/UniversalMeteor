package me.blueslime.meteor.bukkit.viaversion;

import com.viaversion.viaversion.api.Via;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.minecraft.model.ClientProtocols;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.event.*;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;
import java.util.Objects;

/** Install only in a host whose plugin declares softdepend: [ViaVersion]. Never initializes Via. */
public final class BukkitViaVersion {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:bukkit-viaversion");

    private BukkitViaVersion() {}

    public static HostFeature feature(Plugin owner) {
        Objects.requireNonNull(owner);
        return HostFeature.of(
            ID,
            context -> new HostFeature.Session() {
                private RegistrationHandle<ViaProtocols> registration;
                private RegistrationHandle<ClientProtocols> protocolCapability;
                private ViaProtocols versions;
                private Listener listener;

                @Override
                public void start() {
                    var manager = owner.getServer().getPluginManager();
                    var via = manager.getPlugin("ViaVersion");
                    if (via == null
                        || !via.isEnabled()
                        || !Via.getManager().isInitialized()) {
                        throw new IllegalStateException(
                            "Enable ViaVersion before installing its Meteor feature"
                        );
                    }
                    versions = new ViaProtocols(Via.getAPI());
                    listener = new Listener() {
                        @EventHandler
                        public void disabled(PluginDisableEvent event) {
                            if (event.getPlugin() == via) {
                                versions.retire();
                            }
                        }
                    };
                    manager.registerEvents(listener, owner);
                    registration = context.services().register(ViaProtocols.class, versions);
                    protocolCapability = context.services()
                        .register(ClientProtocols.class, versions);
                }

                @Override
                public void quiesce() {
                    if (versions != null) {
                        versions.retire();
                    }
                }

                @Override
                public void close() {
                    quiesce();
                    if (listener != null) {
                        HandlerList.unregisterAll(listener);
                    }
                    if (protocolCapability != null) {
                        protocolCapability.close();
                    }
                    if (registration != null) {
                        registration.close();
                    }
                }
            }
        );
    }
}
