package me.blueslime.meteor.text.legacy;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.text.api.Text;

class LegacyTextTest {
    @Test
    void formats() {
        var t = LegacyText.parse("&aHello &lthere &r!");
        assertEquals("Hello there !", t.plain());
        assertEquals(0x55FF55, t.spans().getFirst().style().rgb());
        assertTrue(t.spans().get(1).style().decorations().contains(Text.Decoration.BOLD));
        assertEquals(t, new LegacyText(true).parse(new LegacyText(true).render(t)));
    }

    @Test
    void rgb() {
        var t = LegacyText.parse("&#123456Hi");
        assertTrue(new LegacyText(true).render(t).contains("§x§1§2§3§4§5§6"));
        assertFalse(new LegacyText(false).render(t).contains("§x"));
    }

    @Test
    void gradient() {
        var t = Text.gradient("A😀B", 0, 0xffffff, Text.Style.plain());
        assertEquals(3, t.spans().size());
        assertEquals(0x808080, t.spans().get(1).style().rgb());
        assertEquals("A😀B", t.plain());
    }

    @Test
    void literalInjection() {
        assertFalse(new LegacyText(true).render(Text.plain("§cfoo")).contains("§c"));
    }
}
