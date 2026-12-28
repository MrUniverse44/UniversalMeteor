package me.blueslime.meteor.compat.v3;

import me.blueslime.meteor.color.UniversalColorParser;
import me.blueslime.meteor.color.renders.*;
import me.blueslime.meteor.utilities.colors.JavaColorUtils;
import me.blueslime.meteor.utilities.consumer.PluginConsumer;
import me.blueslime.meteor.utilities.text.TextReplacer;
import me.blueslime.meteor.utilities.tools.Tools;
import net.kyori.adventure.text.Component;
import java.awt.Color;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LegacyColorUtilitiesTest {
    @Test
    void commonV3ControlsRgbTagGradientAndLiteralAmpersand() {
        var spans = UniversalColorParser.parse("&aGreen &lbold&r plain && &x123456hex");
        assertEquals(
            "Green bold plain & hex",
            UniversalColorParser.stripColor("&aGreen &lbold&r plain && &x123456hex")
        );
        assertEquals("#55ff55", spans.getFirst().color.toHex());
        assertTrue(spans.get(1).bold);
        assertEquals("#123456", spans.getLast().color.toHex());
        var gradient = UniversalColorParser.parse("<gradient:#000000,#ffffff>ABC</gradient>");
        assertEquals(
            List.of("#000000", "#808080", "#ffffff"),
            gradient.stream().map(s -> s.color.toHex()).toList()
        );
        assertEquals("😀a", UniversalColorParser.stripColor("<gradient:#123,#fff>😀a</gradient>"));
        assertEquals("word", UniversalColorParser.stripColor("<#112233>word</#>"));
        assertEquals("word", UniversalColorParser.stripColor("<red>word</red>"));
    }

    @Test
    void legacyRendererSdkTypesAndInteractiveGuards() {
        assertTrue(StringRenderer.translate("&ahello").contains("hello"));
        assertEquals(
            ComponentRenderer.translate("&ahello"),
            VelocitySpongeRenderer.translate("&ahello")
        );
        var bungee = BungeeRenderer.translate("<click:run_command:/example>ok</click>");
        assertEquals("/example", bungee[0].getClickEvent().getValue());
        assertEquals(1, ComponentRenderer.translateList(List.of("x")).size());
        assertEquals("ok", BungeeRenderer.translateAsSingle("ok").toPlainText());
        assertThrows(
            IllegalArgumentException.class,
            () -> ComponentRenderer.translate("<click:open_url:'file:///tmp/x'>x</click>")
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> UniversalColorParser.parse(
                "<gradient:#000,#fff>" + "x".repeat(4097) + "</gradient>"
            )
        );
        assertThrows(
            IllegalArgumentException.class,
            () -> UniversalColorParser.parse("x".repeat(32769))
        );
    }

    @Test
    void familiarUtilityOperations() {
        assertEquals(42, Tools.toInteger("42", -1));
        assertEquals(-1, Tools.toInteger("bad", -1));
        assertEquals(4L, Tools.toLong("4", 0));
        assertTrue(Tools.isByte("127"));
        assertEquals(new Color(1, 2, 3, 4), JavaColorUtils.getColor("#01020304"));
        assertEquals(
            "Hi Alice 5",
            TextReplacer.builder()
                .replace("%player%", "Alice")
                .replace("%count%", 5)
                .apply("Hi %player% %count%")
        );
        assertThrows(
            UnsupportedOperationException.class,
            () -> TextReplacer.EMPTY.replace("x", "y")
        );
        assertEquals(
            7,
            PluginConsumer.ofUnchecked(
                () -> {
                    throw new IllegalStateException();
                },
                e -> {},
                () -> 7
            )
        );
    }
}
