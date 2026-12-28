package me.blueslime.meteor.text.adventure;

import me.blueslime.meteor.text.api.*;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.*;

/** Converts literal spans directly. Never interprets untrusted MiniMessage. */
public final class AdventureText implements TextRenderer<Component> {
    @Override
    public Component render(Text text) {
        var result = Component.text();
        for (var span : text.spans()) {
            var part = Component.text(span.content());
            if (span.style().rgb() != null) {
                part = part.color(TextColor.color(span.style().rgb()));
            }
            for (var d : Text.Decoration.values()) {
                part = part.decoration(
                    TextDecoration.valueOf(d.name()),
                    span.style().decorations().contains(d)
                );
            }
            result.append(part);
        }
        return result.build();
    }
}
