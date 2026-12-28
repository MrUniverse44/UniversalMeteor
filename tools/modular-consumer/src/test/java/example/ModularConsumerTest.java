package example;

import me.blueslime.meteor.container.api.ServiceKey;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** Detect accidental transitive coupling using the actual Maven consumer classpath. */
class ModularConsumerTest {
    @Test
    void coreRegistryWorksAndUnselectedFeaturesStayOffTheClasspath() {
        try (var registry = new ServiceContainer()) {
            var key = ServiceKey.of(String.class, "hello");
            registry.register(key, "Meteor");
            assertEquals("Meteor", registry.require(key));
        }

        check(
            Boolean.getBoolean("modular.sqlite"),
            "me.blueslime.meteor.storage.sqlite.SqliteStorage"
        );
        check(Boolean.getBoolean("modular.sqlite"), "org.sqlite.JDBC");
        check(
            Boolean.getBoolean("modular.commands"),
            "me.blueslime.meteor.commands.annotations.AnnotatedCommands"
        );
        check(
            Boolean.getBoolean("modular.pubsub"),
            "me.blueslime.meteor.messaging.valkey.ValkeyTransport"
        );

        check(
            Boolean.getBoolean("modular.streams"),
            "me.blueslime.meteor.messaging.valkey.streams.ValkeyStreamTransport"
        );
        check(
            Boolean.getBoolean("modular.migration"),
            "me.blueslime.meteor.storage.migration.MigrationPlan"
        );

        check(
            Boolean.getBoolean("modular.auth"),
            "me.blueslime.meteor.messaging.auth.ed25519.AuthenticatedTransports"
        );
        check(
            Boolean.getBoolean("modular.pubsub") || Boolean.getBoolean("modular.streams"),
            "me.blueslime.meteor.valkey.client.ValkeyClient"
        );

        check(
            Boolean.getBoolean("modular.mapper") || Boolean.getBoolean("modular.sqlite"),
            "me.blueslime.meteor.storage.codec.StorageMapper"
        );
        check(
            Boolean.getBoolean("modular.presentation"),
            "me.blueslime.meteor.minecraft.items.api.ItemDefinition"
        );
        check(
            Boolean.getBoolean("modular.presentation"),
            "me.blueslime.meteor.minecraft.ui.api.MenuDefinition"
        );
        check(
            Boolean.getBoolean("modular.presentation"),
            "me.blueslime.meteor.minecraft.scoreboards.catalog.SidebarCatalog"
        );
        check(
            Boolean.getBoolean("modular.worldgen"),
            "me.blueslime.meteor.compute.worldgen.ChunkTerrainPlanner"
        );

        assertEquals(
            Boolean.getBoolean("modular.hytale"),
            ModularConsumerTest.class
                .getClassLoader()
                .getResource("me/blueslime/meteor/hytale/core/HytaleCore.class") != null
        );
        // These are never part of this consumer unless explicitly selected by a different build.
        for (String type : new String[] {
            "me.blueslime.meteor.storage.mongodb.MongoStorage",
            "com.mongodb.client.MongoClient",
            "com.mysql.cj.jdbc.Driver",
            "org.postgresql.Driver",
            "org.mariadb.jdbc.Driver",
            "me.blueslime.meteor.messaging.rabbitmq.durable.RabbitMqDurableTransport",
            "com.rabbitmq.client.ConnectionFactory",
            "org.bukkit.Bukkit",
            "com.velocitypowered.api.proxy.ProxyServer",
            "com.hypixel.hytale.server.core.plugin.JavaPlugin",
            "ru.hytalemodding.lineage.api.Lineage",
            "me.blueslime.meteor.bukkit.scoreboards.BukkitScoreboards",
            "me.blueslime.meteor.compute.ffm.RustTerrainComputer",
            "net.md_5.bungee.api.plugin.Plugin",
            "com.github.benmanes.caffeine.cache.Cache",
            "com.mojang.brigadier.CommandDispatcher",
            "me.blueslime.meteor.container.processor.ContainerProcessor",
            "me.blueslime.meteor.container.javac.ContainerJavacPlugin",
            "me.blueslime.meteor.commands.processor.CommandProcessor",
            "me.blueslime.meteor.minecraft.status.runtime.StatusRouter",
            "com.github.retrooper.packetevents.PacketEvents",
            "org.openjdk.jmh.Main"
        }) {
            check(false, type);
        }
    }

    private static void check(boolean present, String type) {
        if (present) {
            assertDoesNotThrow(
                () -> Class.forName(type, false, ModularConsumerTest.class.getClassLoader()),
                type
            );
        } else {
            assertThrows(
                ClassNotFoundException.class,
                () -> Class.forName(type, false, ModularConsumerTest.class.getClassLoader()),
                type
            );
        }
    }
}
