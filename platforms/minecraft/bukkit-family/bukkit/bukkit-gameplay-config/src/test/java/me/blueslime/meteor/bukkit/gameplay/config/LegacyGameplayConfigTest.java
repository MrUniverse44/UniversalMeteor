package me.blueslime.meteor.bukkit.gameplay.config;

import me.blueslime.meteor.actions.api.*;
import me.blueslime.meteor.actions.compiler.ActionCompiler;
import me.blueslime.meteor.minecraft.scoreboards.catalog.SidebarCatalog;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import me.blueslime.meteor.minecraft.ui.api.MenuClick;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyGameplayConfigTest {
    private final GameplayBindings bindings = new GameplayBindings(
        "demo",
        new ActionCompiler(
            List.of(
                new ActionCompiler.Definition(
                    "message",
                    Set.of(),
                    (n, c) -> ctx -> () -> CompletableFuture
                        .completedFuture(
                            ActionInstruction.Result.CONTINUE
                        )
                )
            )
        ),
        new ActionCompiler.Compilation(
            ExpressionSchema.standard(Map.of("players", Expression.Type.NUMBER)),
            Set.of(),
            (id, c) -> Optional.empty(),
            ExpressionRuntime.standard()
        )
    );

    private static String fixture(String resource) throws Exception {
        try (var stream = LegacyGameplayConfigTest.class.getResourceAsStream("/" + resource)) {
            return new String(
                Objects.requireNonNull(stream).readAllBytes(),
                StandardCharsets.UTF_8
            );
        }
    }

    private ActionContext context(String locale, String... permissions) {
        var a = new HashMap<String, String>();
        a.put("locale", locale);
        for (var permission : permissions) {
            a.put("permission:" + permission, "true");
        }
        return new ActionContext(
            Optional.of(UUID.randomUUID()),
            Map.of("players", Expression.Value.of(BigDecimal.valueOf(12))),
            a
        );
    }

    @Test
    void v3MenuSchemaPreservesPlacementPoliciesAndSpecificInteractions() throws Exception {
        var m = new LegacyMenuConfig(bindings).yaml("selector", fixture("v3-menu.yml"));
        assertEquals(3, m.rows());
        assertEquals(Set.of(0, 1, 8), m.buttons().keySet());
        assertEquals("Selector", m.title().apply(context("es-ES")).plain());
        assertEquals(1, m.onOpen().steps().size());
        assertEquals(1, m.onDenied().steps().size());
        assertEquals(1, m.onClose().steps().size());
        assertTrue(m.openCondition().test(context("es-ES", "server.admin")));
        assertFalse(m.openCondition().test(context("es-ES")));
        assertTrue(m.policy().allowPlayerInventoryClicks());
        assertFalse(m.policy().allowPlayerInventoryDrag());
        var b = m.buttons().get(0);
        assertEquals(m.buttons().get(8), b);
        assertEquals("COMPASS", b.item().material());
        var right = b.interaction(MenuClick.RIGHT).orElseThrow();
        assertFalse(right.condition().test(context("es-ES")));
        assertTrue(right.condition().test(context("es-ES", "server.select")));
        assertEquals(1, right.denied().steps().size());
        assertEquals(1, b.interaction(MenuClick.LEFT).orElseThrow().allowed().steps().size());
    }

    @Test
    void localizedAndStaticScoreboardsCompilePriorityConditionsAndText() throws Exception {
        var c = new LegacySidebarConfig(bindings);
        var definitions = c.localizedYaml(fixture("v3-sidebars.yml"));
        var catalog = new SidebarCatalog();
        catalog.replace(definitions);
        var frame = catalog.select(context("es-ES", "scoreboard.lobby")).orElseThrow();
        assertEquals("Vestíbulo", frame.title().plain());
        assertEquals("Jugadores: 12", frame.lines().getFirst().plain());
        assertTrue(catalog.select(context("es-ES")).isEmpty());
        assertEquals(
            "Lobby",
            catalog.select(context("en-US", "scoreboard.lobby")).orElseThrow().title().plain()
        );
        catalog.replace(
            c.staticYaml(
                """
                    scoreboards:
                      lobby:
                        priority: 5
                        title: Default
                        lines: ["Players"]
                      vip:
                        priority: 8
                        title: VIP
                        display-conditions: ["permission:vip"]
                    """
            )
        );
        assertEquals("VIP", catalog.select(context("en-US", "vip")).orElseThrow().title().plain());
        assertEquals("Default", catalog.select(context("es-ES")).orElseThrow().title().plain());
    }

    @Test
    void legacyMetadataUsesActualCommaSeparatedConfigurationKeys() {
        var m = new LegacyMenuConfig(bindings)
            .yaml(
                "metadata",
                """
                    menu-settings: {rows: 1}
                    items:
                      book:
                        material: WRITTEN_BOOK
                        slot: 0
                        book:
                          title: Rules
                          author: Server
                          pages: ["Welcome"]
                      boots:
                        material: LEATHER_BOOTS
                        slot: 1
                        armor-color: "4,5,6"
                        enchantments: ["minecraft:unbreaking,3", "mending"]
                        damage: 2
                        item-flags: ["HIDE_ENCHANTS"]
                        policy: {allow-move: false, allow-drop: false}
                      potion:
                        material: POTION
                        slot: 2
                        potion-type: SWIFTNESS
                        potion-color: "#123456"
                    """
            );
        var book = m.buttons().get(0).item().options().book().orElseThrow();
        assertEquals("Rules", book.title().orElseThrow().apply(context("en-US")).plain());
        var armor = m.buttons().get(1).item().options();
        assertEquals(0x040506, armor.leatherColor().getAsInt());
        assertEquals(2, armor.enchantments().size());
        assertTrue(armor.unsafeEnchantments());
        var potion = m.buttons().get(2).item().options().potion().orElseThrow();
        assertEquals("minecraft:swiftness", potion.base().orElseThrow().toString());
        assertEquals(0x123456, potion.color().getAsInt());
    }

    @Test
    void legacyConditionComparisonPreservesVariablesAndContext() {
        var t = context("es-ES", "vip");
        assertTrue(
            bindings.conditions(
                List.of(
                    "<context source=variable> players >= 12",
                    "<exists variable=players>",
                    "<context key=locale operator=equals value=es-ES>"
                ),
                "all"
            )
                .test(t)
        );
        assertFalse(bindings.conditions(List.of("<context> missing != 12"), "all").test(t));
        assertTrue(
            bindings.conditions(List.of("!<exists key=missing>", "<perm> vip"), "all").test(t)
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> bindings.conditions(List.of("<placeholder> %undeclared% == 1"), "all")
        );
        assertThrows(IllegalArgumentException.class, () -> bindings.text("%undeclared%"));
    }

    @Test
    void v3ScoreboardAnimationSlotsAndUnicodeFrames() {
        var now = new java.util.concurrent.atomic.AtomicLong();
        var converter = new LegacySidebarConfig(bindings, now::get, Map.of());
        var catalog = new SidebarCatalog();
        catalog.replace(
            converter.staticYaml(
                """
                    animations:
                      title:
                        type: ROTATE_LINES
                        update-interval-in-ms: 100
                        lines: ["&aFirst", "&bSecond"]
                      scroll:
                        type: SCROLL_LEFT
                        update-interval-in-ms: 100
                        text: "😀ab"
                      writing:
                        type: WRITING_IN_AND_OUT
                        update-interval-in-ms: 100
                        text: "Hi"
                    scoreboards:
                      lobby:
                        title: "<anim:title>"
                        lines: ["<anim:scroll>", "<anim:writing>"]
                    """
            )
        );
        now.set(100_000_000);
        var frame = catalog.select(context("en-US")).orElseThrow();
        assertEquals("Second", frame.title().plain());
        assertEquals("ab😀", frame.lines().getFirst().plain());
        assertEquals("H", frame.lines().get(1).plain());
        assertThrows(
            IllegalArgumentException.class,
            () -> converter.staticYaml("scoreboards: {lobby: {title: '<anim:unknown>'}}")
        );
    }

    @Test
    void unsupportedPoliciesUnknownKeysAndDuplicateSlotsFail() {
        var menu = new LegacyMenuConfig(bindings);
        assertThrows(
            IllegalArgumentException.class,
            () -> menu.yaml("unsafe", "menu-settings: {overwrite-listeners: true}")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> menu.yaml("bad", "items: {a: {material: COMPASS, animation: {}}}")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> menu.yaml(
                "bad",
                "items: {a: {material: COMPASS, slot: 1}, b: {material: CLOCK, slot: 1}}"
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> new LegacySidebarConfig(bindings)
                .staticYaml(
                    "scoreboards: {a: {display-conditions: [unknown:condition]}}"
                )
        );
    }
}
