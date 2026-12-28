package me.blueslime.meteor.bukkit.packetevents.actions;

import me.blueslime.meteor.bukkit.execution.BukkitExecution;
import me.blueslime.meteor.bukkit.packetevents.core.PacketEventsBridge;
import me.blueslime.meteor.bukkit.packetevents.entities.PacketVirtualEntities;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.container.api.RegistrationHandle;
import me.blueslime.meteor.minecraft.players.api.PlayerDirectory;
import me.blueslime.meteor.minecraft.virtualentities.api.VirtualInteractionSource;
import me.blueslime.meteor.minecraft.skins.api.SkinService;
import me.blueslime.meteor.platforms.runtime.host.*;
import org.bukkit.plugin.Plugin;

/**
 * Borrow the optional initialized PacketEvents adapter and register the prepared visual action
 * factories.
 */
public final class PacketVisualFeature {
    public static final NamespacedKey ID = NamespacedKey.parse("meteor:packet-visuals");

    private PacketVisualFeature() {}

    public static HostFeature feature(Plugin plugin, int capacity, int perViewer) {
        return feature(plugin, capacity, perViewer, NamespacedKey.parse("meteor:bukkit-gameplay"));
    }

    public static HostFeature feature(
        Plugin plugin,
        int capacity,
        int perViewer,
        NamespacedKey executionFeature
    ) {
        return HostFeature.of(
            ID,
            ctx -> new HostFeature.Session() {
                PacketVirtualEntities entities;
                RegistrationHandle<PacketVirtualEntities> e;
                RegistrationHandle<PacketActions> actions;
                RegistrationHandle<VirtualInteractionSource> callbacks;

                @Override
                public void start() {
                    var execution = ctx.services().require(BukkitExecution.class);
                    entities = new PacketVirtualEntities(
                        ctx.services().require(PlayerDirectory.class),
                        ctx.timers(),
                        ID,
                        capacity,
                        perViewer,
                        ctx.io(),
                        error -> plugin.getLogger()
                            .log(
                                java.util.logging.Level.WARNING,
                                "Packet interaction callback failed",
                                error
                            )
                    );
                    plugin.getServer()
                        .getPluginManager()
                        .registerEvents(entities, plugin);
                    e = ctx.services().register(PacketVirtualEntities.class, entities);
                    callbacks = ctx.services()
                        .register(VirtualInteractionSource.class, entities);
                    actions = ctx.services()
                        .register(
                            PacketActions.class,
                            new PacketActions(
                                execution,
                                entities,
                                ctx.services()
                                    .require(
                                        PlayerDirectory.class
                                    ),
                                ctx.services()
                                    .find(SkinService.class)
                            )
                        );
                }

                @Override
                public void quiesce() {
                    if (entities != null) {
                        entities.close();
                    }
                }

                @Override
                public void close() {
                    if (actions != null) {
                        actions.close();
                    }
                    if (callbacks != null) {
                        callbacks.close();
                    }
                    if (e != null) {
                        e.close();
                    }
                }
            },
            PacketEventsBridge.ID,
            executionFeature
        );
    }
}
