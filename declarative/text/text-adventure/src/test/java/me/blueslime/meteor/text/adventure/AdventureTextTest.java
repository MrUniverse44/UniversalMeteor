package me.blueslime.meteor.text.adventure;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import me.blueslime.meteor.text.api.Text;
import net.kyori.adventure.text.TextComponent;

class AdventureTextTest {
    @Test
    void literal() {
        var c = new AdventureText().render(Text.plain("<red>&a"));
        assertEquals("<red>&a", ((TextComponent) c.children().getFirst()).content());
    }
}
