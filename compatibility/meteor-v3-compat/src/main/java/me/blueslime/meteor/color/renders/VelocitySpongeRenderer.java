package me.blueslime.meteor.color.renders;

import java.util.*;
import me.blueslime.meteor.color.UniversalColorParser;
import net.kyori.adventure.text.Component;

/** Original deprecated type, now forwards directly to ComponentRenderer. */
@Deprecated(since = "3.1.13-UMR", forRemoval = true)
public class VelocitySpongeRenderer implements Renderer<Component> {
    public static Component create(String text) {
        return ComponentRenderer.create(text);
    }

    public static Component create(List<UniversalColorParser.Segment> segments) {
        return ComponentRenderer.create(segments);
    }

    public static Component translate(String text) {
        return create(text);
    }

    public static Component translate(List<UniversalColorParser.Segment> segments) {
        return create(segments);
    }

    public static List<Component> translateList(Collection<String> collection) {
        return ComponentRenderer.translateList(collection);
    }

    @Override
    public Component render(List<UniversalColorParser.Segment> segments) {
        return ComponentRenderer.create(segments);
    }

    public static String stripColor(String message) {
        return UniversalColorParser.stripColor(message);
    }
}
