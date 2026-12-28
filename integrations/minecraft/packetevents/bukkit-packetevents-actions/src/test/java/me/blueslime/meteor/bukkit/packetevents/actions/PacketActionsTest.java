package me.blueslime.meteor.bukkit.packetevents.actions;

import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.ActionCompiler;
import me.blueslime.meteor.actions.runtime.ActionRuntime;
import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.concurrency.*;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.minecraft.model.*;
import me.blueslime.meteor.minecraft.players.api.*;
import java.time.Instant;
import me.blueslime.meteor.minecraft.virtualentities.api.VirtualEntity;
import java.time.Duration;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PacketActionsTest {
    @Test
    void audienceIsBoundedWorldFilteredAndFreshForProximity() {
        var world = new WorldId(NamespacedKey.parse("minecraft:overworld"));
        var nether = new WorldId(NamespacedKey.parse("minecraft:nether"));
        var now = Instant.now();
        var center = new MinecraftLocation(world, 0, 64, 0, 0, 0);
        var near = player(world, 2, 64, 3, now);
        var far = player(world, 100, 64, 0, now);
        var stale = player(world, 1, 64, 1, now.minusSeconds(3));
        var other = player(nether, 0, 64, 0, now);
        var directory = new PlayerDirectory.View(
            1,
            Map.of(
                near.id(),
                near,
                far.id(),
                far,
                stale.id(),
                stale,
                other.id(),
                other
            )
        );
        assertEquals(
            List.of(new PacketActions.Viewer(near.id().value(), near.session())),
            PacketActions.selectAudience(directory, center, "nearby", 5, 3, now)
        );
        assertEquals(3, PacketActions.selectAudience(directory, center, "world", 0, 0, now).size());
        assertThrows(
            IllegalArgumentException.class,
            () -> PacketActions.selectAudience(directory, center, "nearby", 1000, 3, now)
        );
    }

    private static PlayerSnapshot player(
        WorldId world,
        double x,
        double y,
        double z,
        Instant instant
    ) {
        return new PlayerSnapshot(
            new PlayerId(UUID.randomUUID()),
            UUID.randomUUID(),
            "Viewer",
            Optional.empty(),
            Optional.of(new MinecraftLocation(world, x, y, z, 0, 0)),
            Locale.US,
            instant
        );
    }

    @Test
    void textureSourcesAreValidatedAndCacheOnly() {
        var hash = "a".repeat(64);
        assertEquals(
            "https://textures.minecraft.net/texture/" + hash,
            PacketActions.texture("hash:" + hash, Optional.empty())
                .orElseThrow()
                .url()
                .toString()
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> PacketActions.texture(
                "https://outside.example/texture/" + hash,
                Optional.empty()
            )
        );
        assertThrows(
            IllegalStateException.class,
            () -> PacketActions.texture("player:Notch", Optional.empty())
        );
    }

    @Test
    void typedVirtualEntityRejectsInconsistentContent() {
        var key = NamespacedKey.parse("minecraft:stone");
        var location = new MinecraftLocation(
            new WorldId(NamespacedKey.parse("minecraft:overworld")),
            0,
            64,
            0,
            0,
            0
        );
        var appearance = new VirtualEntity.Appearance(
            true,
            true,
            2,
            Optional.of(key),
            Optional.empty(),
            Optional.empty()
        );
        assertDoesNotThrow(
            () -> new VirtualEntity(
                UUID.randomUUID(),
                VirtualEntity.Kind.ITEM_DISPLAY,
                location,
                false,
                false,
                Optional.empty(),
                false,
                appearance
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new VirtualEntity(
                UUID.randomUUID(),
                VirtualEntity.Kind.BLOCK_DISPLAY,
                location,
                false,
                false,
                Optional.empty(),
                false,
                appearance
            )
        );
    }

    @Test
    void legacyGroupedCoordinatesAndTypedPayloadAreValidated() {
        var c = new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of()),
            Set.of(),
            (id, ctx) -> Optional.empty(),
            ExpressionRuntime.standard()
        );
        var ctx = ActionContext.player(UUID.randomUUID(), Map.of());
        var world = new WorldId(NamespacedKey.parse("minecraft:overworld"));
        var origin = new MinecraftLocation(world, 10, 64, 20, 0, 0);
        var absolute = PacketLocations.compile(
            new me.blueslime.meteor.actions.compiler.ActionParser()
                .parse(
                    "<particle location-x-y-z-yaw-pitch='5;65;8;90;10'>"
                ),
            c
        )
            .apply(ctx)
            .apply(origin);
        assertEquals(new MinecraftLocation(world, 5, 65, 8, 90, 10), absolute);
        var relative = PacketLocations.compile(
            new me.blueslime.meteor.actions.compiler.ActionParser()
                .parse("<particle offset-x-y-z='2;3;-4'>"),
            c
        )
            .apply(ctx)
            .apply(origin);
        assertEquals(new MinecraftLocation(world, 12, 67, 16, 0, 0), relative);
        var ring = ParticleGeometry.points(ParticleGeometry.Shape.RING, origin, 4, 1, 0, 0, 1);
        assertEquals(4, ring.size());
        assertEquals(11, ring.getFirst().x(), 1e-9);
        assertThrows(
            IllegalArgumentException.class,
            () -> ParticleGeometry.points(
                ParticleGeometry.Shape.HELIX,
                origin,
                129,
                1,
                0,
                1,
                1
            )
        );
        assertEquals(2003, PacketActions.eventId("ENDER_SIGNAL"));
        assertEquals(
            "DUST_COLOR_TRANSITION",
            PacketParticles.name("minecraft:dust_color_transition")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new PacketParticles.Data(
                "BLOCK",
                "",
                "",
                255,
                0,
                0,
                255,
                0,
                0,
                0,
                1,
                0,
                1,
                20,
                0,
                0,
                0
            )
        );
        assertDoesNotThrow(
            () -> new PacketParticles.Data(
                "VIBRATION",
                "",
                "",
                255,
                0,
                0,
                255,
                0,
                0,
                0,
                1,
                0,
                1,
                20,
                0,
                1,
                0
            )
        );
    }

    @Test
    void legacyRelativeEffectsCannotRetireReusedAlias() throws Exception {
        var session = UUID.randomUUID();
        var viewer = UUID.randomUUID();
        var map = new HashMap<UUID, VirtualEntity>();
        var identifiers = new ArrayList<UUID>();
        var updates = new ArrayList<VirtualEntity>();
        var port = new PacketActions.VisualPort() {
            public void check(ActionContext c) {
                c.check();
            }

            public CompletionStage<Void> spawn(
                UUID v,
                UUID s,
                VirtualEntity e,
                Duration ttl
            ) {
                identifiers.add(e.id());
                map.put(e.id(), e);
                return CompletableFuture.completedFuture(null);
            }

            public Optional<VirtualEntity> current(UUID v, UUID e) {
                return Optional.ofNullable(map.get(e));
            }

            public CompletionStage<Void> update(UUID v, VirtualEntity e) {
                updates.add(e);
                map.put(e.id(), e);
                return CompletableFuture.completedFuture(null);
            }

            public CompletionStage<Void> destroy(UUID v, UUID e) {
                map.remove(e);
                return CompletableFuture.completedFuture(null);
            }

            public void particle(UUID v, UUID s, WorldId w, WrapperPlayServerParticle p) {
                throw new AssertionError();
            }
        };
        var expressions = ExpressionRuntime.standard();
        var c = new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of()),
            Set.of(),
            (id, ctx) -> Optional.empty(),
            expressions
        );
        var compiler = new ActionCompiler(new PacketActions(port).definitions());
        var plan = compiler.compile(
            List.of(
                "<spawn-packet-entity with-id=tag type=ARMOR_STAND>",
                "<set-packet-entity-display-name with-id=tag value=obsolete after=80ms>",
                "<destroy-packet-entity with-id=tag>",
                "<spawn-packet-entity id=tag type=ARMOR_STAND>",
                "<set-packet-entity id=tag display-name value=fresh scale=2 boots=diamond_boots>",
                "<join>",
                "<destroy-packet-entity id=tag>"
            ),
            c
        );
        assertTrue(((ActionPlan.At) plan.steps().get(1).timing()).relative());
        var attrs = Map.of(
            "world",
            "minecraft:overworld",
            "x",
            "1",
            "y",
            "2",
            "z",
            "3",
            "yaw",
            "0",
            "pitch",
            "0",
            "meteor.session",
            session.toString()
        );
        try (var io = TaskExecutor.io("legacy-packets", TaskLimits.of(2, 8));
            var runtime = new ActionRuntime(
                io,
                NamespacedKey.parse("test:legacy-packets"),
                expressions,
                4,
                Duration.ofSeconds(2)
            )) {
            var ctx = new ActionContext(Optional.of(viewer), Map.of(), attrs);
            assertEquals(
                ActionExecution.State.COMPLETED,
                runtime.execute(plan, ctx)
                    .result()
                    .toCompletableFuture()
                    .get(2, TimeUnit.SECONDS)
                    .state()
            );
            assertEquals(2, identifiers.size());
            assertNotEquals(identifiers.getFirst(), identifiers.getLast());
            assertEquals(1, updates.size());
            assertEquals("fresh", updates.getFirst().name().orElseThrow().plain());
            assertEquals(2, updates.getFirst().appearance().scale());
            assertEquals(
                "minecraft:diamond_boots",
                updates.getFirst()
                    .appearance()
                    .equipment()
                    .get(VirtualEntity.Equipment.BOOTS)
                    .toString()
            );
            assertTrue(map.isEmpty());
        }
    }

    @Test
    void preparedVisualUsesInvocationLocalIdAndSnapshots() throws Exception {
        var session = UUID.randomUUID();
        var viewer = UUID.randomUUID();
        var map = new HashMap<UUID, VirtualEntity>();
        var seen = new ArrayList<String>();
        var identifiers = new ArrayList<UUID>();
        var port = new PacketActions.VisualPort() {
            public void check(ActionContext c) {
                c.check();
            }

            public CompletionStage<Void> spawn(
                UUID v,
                UUID s,
                VirtualEntity e,
                Duration ttl
            ) {
                assertEquals(session, s);
                assertEquals(viewer, v);
                assertEquals(Duration.ofSeconds(2), ttl);
                map.put(e.id(), e);
                seen.add(e.name().orElseThrow().plain());
                identifiers.add(e.id());
                return CompletableFuture.completedFuture(null);
            }

            public Optional<VirtualEntity> current(UUID v, UUID e) {
                return Optional.ofNullable(map.get(e));
            }

            public CompletionStage<Void> update(UUID v, VirtualEntity e) {
                map.put(e.id(), e);
                seen.add(e.name().orElseThrow().plain());
                return CompletableFuture.completedFuture(null);
            }

            public CompletionStage<Void> destroy(UUID v, UUID e) {
                map.remove(e);
                return CompletableFuture.completedFuture(null);
            }

            public void particle(UUID v, UUID s, WorldId w, WrapperPlayServerParticle p) {
                throw new AssertionError("Not part of test");
            }
        };
        var compiler = new ActionCompiler(new PacketActions(port).definitions());
        var expressions = ExpressionRuntime.standard();
        var compilation = new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of("count", Type.NUMBER)),
            Set.of(),
            (id, c) -> Optional.empty(),
            expressions
        );
        String value = "$" + "{count}";
        var plan = compiler.compile(
            List.of(
                "<create-packet-entity id=title type=TEXT_DISPLAY ttl=2s at=2ms text="
                    + value
                    + ">",
                "<set-variable name=count value='count + 1'>",
                "<set-packet-entity id=title property=text at=3ms value="
                    + value
                    + ">",
                "<join>",
                "<set-packet-entity id=title property=text value=" + value + ">",
                "<destroy-packet-entity id=title at=40ms>"
            ),
            compilation
        );
        var attrs = Map.of(
            "world",
            "minecraft:overworld",
            "x",
            "1",
            "y",
            "2",
            "z",
            "3",
            "yaw",
            "0",
            "pitch",
            "0",
            "meteor.session",
            session.toString()
        );
        try (var io = TaskExecutor.io("packets-test", TaskLimits.of(2, 8));
            var runtime = new ActionRuntime(
                io,
                NamespacedKey.parse("test:packets"),
                expressions,
                4,
                Duration.ofSeconds(2)
            )) {
            for (int count = 0; count < 2; count++) {
                var c = new ActionContext(
                    Optional.of(viewer),
                    Map.of("count", Value.of(BigDecimal.ONE)),
                    attrs
                );
                assertEquals(
                    ActionExecution.State.COMPLETED,
                    runtime.execute(plan, c)
                        .result()
                        .toCompletableFuture()
                        .get(2, TimeUnit.SECONDS)
                        .state()
                );
                assertTrue(map.isEmpty());
            }
            assertEquals(List.of("1", "2", "2", "1", "2", "2"), seen);
            assertNotEquals(identifiers.getFirst(), identifiers.getLast());
        }
    }
}
