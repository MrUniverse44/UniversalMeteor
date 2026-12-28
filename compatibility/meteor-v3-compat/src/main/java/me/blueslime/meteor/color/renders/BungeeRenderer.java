package me.blueslime.meteor.color.renders;

import java.util.*;
import me.blueslime.meteor.color.UniversalColorParser;
import me.blueslime.meteor.text.bungeecord.BungeeText;
import net.md_5.bungee.api.chat.*;
import net.md_5.bungee.api.chat.hover.content.Text;

@SuppressWarnings("deprecation")
@Deprecated
public class BungeeRenderer implements Renderer<BaseComponent[]> {
    private static final BungeeRenderer INSTANCE = new BungeeRenderer();

    public static BaseComponent[] create(String text) {
        return create(UniversalColorParser.parse(text));
    }

    public static BaseComponent[] create(List<UniversalColorParser.Segment> segments) {
        return INSTANCE.render(segments);
    }

    public static BaseComponent[] translate(String text) {
        return create(text);
    }

    public static BaseComponent[] translate(List<UniversalColorParser.Segment> segments) {
        return create(segments);
    }

    public static List<BaseComponent[]> translateList(Collection<String> collection) {
        return collection.stream()
            .map(BungeeRenderer::translate)
            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    public static TextComponent translateAsSingle(String text) {
        return new TextComponent(translate(text));
    }

    public static List<TextComponent> translateListAsSingles(Collection<String> collection) {
        return collection.stream()
            .map(BungeeRenderer::translateAsSingle)
            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    @Override
    public BaseComponent[] render(List<UniversalColorParser.Segment> segments) {
        return render(segments, 0);
    }

    private BaseComponent[] render(List<UniversalColorParser.Segment> segments, int depth) {
        if (depth > 4) {
            throw new IllegalArgumentException("Hover nesting limit");
        }
        UniversalColorParser.toText(segments);
        var renderer = new BungeeText();
        var out = new ArrayList<BaseComponent>();
        for (var s : segments) {
            var part = renderer.render(UniversalColorParser.toText(List.of(s)))[0];
            if (s.clickAction != null && s.clickValue != null) {
                ComponentRenderer.check(s.clickValue);
                String value = s.clickAction == UniversalColorParser.ClickAction.OPEN_URL
                    ? ComponentRenderer.validateUrl(s.clickValue)
                    : s.clickValue;
                part.setClickEvent(
                    new ClickEvent(ClickEvent.Action.valueOf(s.clickAction.name()), value)
                );
            }
            if (s.hoverValue != null) {
                ComponentRenderer.check(s.hoverValue);
                part.setHoverEvent(
                    new HoverEvent(
                        HoverEvent.Action.SHOW_TEXT,
                        new Text(
                            render(
                                UniversalColorParser.parse(s.hoverValue),
                                depth + 1
                            )
                        )
                    )
                );
            }
            out.add(part);
        }
        return out.toArray(BaseComponent[]::new);
    }

    public static String stripColor(String message) {
        return UniversalColorParser.stripColor(message);
    }
}
