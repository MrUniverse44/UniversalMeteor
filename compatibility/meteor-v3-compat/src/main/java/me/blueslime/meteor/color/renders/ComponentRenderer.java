package me.blueslime.meteor.color.renders;

import java.util.*;
import me.blueslime.meteor.color.UniversalColorParser;
import me.blueslime.meteor.text.adventure.AdventureText;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.*;

/**
 * Trusted legacy configured click/hover tags are scoped to this renderer, never to neutral v4 text.
 */
@Deprecated
public class ComponentRenderer implements Renderer<Component> {
    private static final ComponentRenderer INSTANCE = new ComponentRenderer();

    public static Component create(String text) {
        return create(UniversalColorParser.parse(text));
    }

    public static Component create(List<UniversalColorParser.Segment> segments) {
        return INSTANCE.render(segments);
    }

    public static Component translate(String text) {
        return create(text);
    }

    public static Component translate(List<UniversalColorParser.Segment> segments) {
        return create(segments);
    }

    public static List<Component> translateList(Collection<String> collection) {
        return collection.stream()
            .map(ComponentRenderer::translate)
            .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    @Override
    public Component render(List<UniversalColorParser.Segment> segments) {
        return render(segments, 0);
    }

    private Component render(List<UniversalColorParser.Segment> segments, int depth) {
        if (depth > 4) {
            throw new IllegalArgumentException("Hover nesting limit");
        }
        UniversalColorParser.toText(segments);
        var renderer = new AdventureText();
        var out = Component.empty();
        for (var s : segments) {
            Component part = renderer.render(UniversalColorParser.toText(List.of(s)));
            if (s.clickAction != null && s.clickValue != null) {
                var action = switch (s.clickAction) {
                case RUN_COMMAND -> ClickEvent.runCommand(s.clickValue);
                case COPY_TO_CLIPBOARD -> ClickEvent.copyToClipboard(s.clickValue);
                case SUGGEST_COMMAND -> ClickEvent.suggestCommand(s.clickValue);
                case OPEN_URL -> ClickEvent.openUrl(validateUrl(s.clickValue));
                };
                check(s.clickValue);
                part = part.clickEvent(action);
            }
            if (s.hoverValue != null) {
                check(s.hoverValue);
                part = part.hoverEvent(
                    HoverEvent.showText(
                        render(
                            UniversalColorParser.parse(s.hoverValue),
                            depth + 1
                        )
                    )
                );
            }
            out = out.append(part);
        }
        return out;
    }

    static void check(String v) {
        if (v.length() > 2048 || v.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Legacy interactive text limit");
        }
    }

    static String validateUrl(String value) {
        check(value);
        var uri = java.net.URI.create(value);
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
            || uri.getHost() == null
            || uri.getUserInfo() != null) {
            throw new IllegalArgumentException("Click URL must be HTTP(S)");
        }
        return value;
    }

    public static String stripColor(String message) {
        return UniversalColorParser.stripColor(message);
    }
}
