package me.blueslime.meteor.text.bungeecord;

import me.blueslime.meteor.text.api.*;
import net.md_5.bungee.api.ChatColor;
import net.md_5.bungee.api.chat.*;
import java.util.*;

public final class BungeeText implements TextRenderer<BaseComponent[]> {
    @Override
    public BaseComponent[] render(Text text) {
        List<BaseComponent> result = new ArrayList<>();
        for (var span : text.spans()) {
            var c = new TextComponent(span.content());
            if (span.style().rgb() != null) {
                c.setColor(ChatColor.of(new java.awt.Color(span.style().rgb())));
            }
            var d = span.style().decorations();
            c.setBold(d.contains(Text.Decoration.BOLD));
            c.setItalic(d.contains(Text.Decoration.ITALIC));
            c.setUnderlined(d.contains(Text.Decoration.UNDERLINED));
            c.setStrikethrough(d.contains(Text.Decoration.STRIKETHROUGH));
            c.setObfuscated(d.contains(Text.Decoration.OBFUSCATED));
            result.add(c);
        }
        return result.toArray(BaseComponent[]::new);
    }
}
