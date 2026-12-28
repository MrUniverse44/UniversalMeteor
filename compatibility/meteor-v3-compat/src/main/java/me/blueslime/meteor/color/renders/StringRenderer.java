package me.blueslime.meteor.color.renders;

import java.util.*;
import me.blueslime.meteor.color.UniversalColorParser;
import me.blueslime.meteor.text.legacy.LegacyText;

/**
 * Retains v3 entry points, delegates to v4 safe legacy rendering (not byte-identical section
 * codes).
 */
@Deprecated
public class StringRenderer implements Renderer<String> {
    private static final StringRenderer INSTANCE = new StringRenderer();

    public static String create(String text) {
        return create(UniversalColorParser.parse(text));
    }

    public static String create(List<UniversalColorParser.Segment> segments) {
        return INSTANCE.render(segments);
    }

    public static String translate(String text) {
        return create(text);
    }

    public static String translate(List<UniversalColorParser.Segment> segments) {
        return create(segments);
    }

    @Override
    public String render(List<UniversalColorParser.Segment> segments) {
        return new LegacyText(true).render(UniversalColorParser.toText(segments));
    }

    public static String stripColor(String message) {
        return UniversalColorParser.stripColor(message);
    }
}
