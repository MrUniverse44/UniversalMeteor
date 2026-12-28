package me.blueslime.meteor.text.bungeecord;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.text.api.Text;
import net.md_5.bungee.api.chat.TextComponent;

class BungeeTextTest {
    @Test
    void literal() {
        var c = new BungeeText().render(Text.plain("&a<red>"));
        assertEquals("&a<red>", ((TextComponent) c[0]).getText());
    }
}
