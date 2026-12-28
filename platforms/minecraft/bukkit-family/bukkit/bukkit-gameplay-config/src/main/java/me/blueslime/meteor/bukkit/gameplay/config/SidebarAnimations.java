package me.blueslime.meteor.bukkit.gameplay.config;

import me.blueslime.meteor.actions.api.ActionContext;
import me.blueslime.meteor.text.api.Text;
import java.util.*;
import java.util.function.*;
import java.util.regex.Pattern;

/** Compiles v3 scoreboard animation definitions and <anim:id> slots once. */
final class SidebarAnimations {
    private static final Pattern SLOT = Pattern.compile("<anim:([A-Za-z0-9_-]+)>|<player>");
    private final Map<String, Function<ActionContext, Text>> animations;
    private final GameplayBindings bindings;

    SidebarAnimations(
        ConfigNode source,
        GameplayBindings bindings,
        LongSupplier monotonic,
        Map<String, LegacySidebarConfig.AnimationFactory> custom
    ) {
        this.bindings = bindings;
        var map = new LinkedHashMap<String, Function<ActionContext, Text>>();
        if (source.keys().size() > 512) {
            throw source.fail("Animation limit");
        }
        long started = monotonic.getAsLong();
        LongSupplier elapsed = () -> Math.max(0, monotonic.getAsLong() - started);
        for (String id : source.keys()) {
            if (!id.matches("[A-Za-z0-9_-]{1,64}")) {
                throw source.fail("Invalid animation id " + id);
            }
            var n = source.child(id);
            String type = n.text("type", "").toUpperCase(Locale.ROOT);
            if (custom.containsKey(type)) {
                map.put(
                    id,
                    Objects.requireNonNull(
                        custom.get(type).compile(n.object(), bindings, elapsed)
                    )
                );
                continue;
            }
            n.only("type", "update-interval-in-ms", "lines", "text");
            int defaultInterval = type.startsWith("SCROLL_") ? 150 : 500;
            int ms = n.integer("update-interval-in-ms", defaultInterval);
            if (ms < 1 || ms > 3_600_000) {
                throw n.fail("Invalid animation interval");
            }
            long interval = ms * 1_000_000L;
            var clock = (LongSupplier) () -> elapsed.getAsLong() / interval;
            if (type.equals("ROTATE_LINES")) {
                if (n.has("text")) {
                    throw n.fail("ROTATE_LINES requires lines only");
                }
                var lines = n.strings("lines");
                if (lines.isEmpty() || lines.size() > 512) {
                    throw n.fail("Animation line limit");
                }
                var frames = lines.stream().map(this::plainTemplate).toList();
                map.put(
                    id,
                    ctx -> frames.get((int) Math.floorMod(clock.getAsLong(), frames.size()))
                        .apply(ctx)
                );
            } else {
                if (n.has("lines")) {
                    throw n.fail("Text animation requires text only");
                }
                if (!Set.of(
                    "WRITING_IN",
                    "WRITING_IN_AND_OUT",
                    "SCROLL_LEFT",
                    "SCROLL_RIGHT",
                    "SCROLL_BOUNCE"
                )
                    .contains(type)) {
                    throw n.fail("Unknown animation type " + type);
                }
                var template = plainTemplate(n.text("text", ""));
                map.put(id, ctx -> render(type, template.apply(ctx), clock.getAsLong()));
            }
        }
        animations = Map.copyOf(map);
    }

    private Function<ActionContext, Text> plainTemplate(String source) {
        return compile(source, Map.of());
    }

    Function<ActionContext, Text> template(String source) {
        return compile(source, animations);
    }

    private Function<ActionContext, Text> compile(
        String source,
        Map<String, Function<ActionContext, Text>> definitions
    ) {
        var parts = new ArrayList<Function<ActionContext, Text>>();
        var matcher = SLOT.matcher(source);
        int start = 0;
        while (matcher.find()) {
            if (matcher.start() > start) {
                parts.add(bindings.text(source.substring(start, matcher.start())));
            }
            String id = matcher.group(1);
            if (id == null) {
                parts.add(ctx -> Text.plain(ctx.attributes().getOrDefault("name", "")));
            } else {
                parts.add(
                    Objects.requireNonNull(
                        definitions.get(id),
                        "Unknown or nested sidebar animation " + id
                    )
                );
            }
            start = matcher.end();
        }
        if (start < source.length()) {
            parts.add(bindings.text(source.substring(start)));
        }
        if (parts.isEmpty()) {
            return ctx -> Text.plain("");
        }
        if (parts.size() == 1) {
            return parts.getFirst();
        }
        var compiled = List.copyOf(parts);
        return ctx -> {
            var spans = new ArrayList<Text.Span>();
            for (var part : compiled) {
                spans.addAll(part.apply(ctx).spans());
            }
            return new Text(spans);
        };
    }

    private record Glyph(
        int codepoint,
        Text.Style style
    ) {}

    static Text render(String type, Text text, long tick) {
        var glyphs = new ArrayList<Glyph>();
        for (var span : text.spans()) {
            span.content().codePoints().forEach(cp -> glyphs.add(new Glyph(cp, span.style())));
        }
        int size = glyphs.size();
        if (size > 512) {
            throw new IllegalArgumentException("Animated text exceeds 512 code points");
        }
        if (size == 0) {
            return text;
        }
        int offset = 0, length = size;
        switch (type) {
        case "WRITING_IN" -> length = (int) Math.floorMod(tick, size + 1);
        case "WRITING_IN_AND_OUT" -> {
            int frame = (int) Math.floorMod(tick, 2 * size + 2);
            length = frame <= size ? frame : frame <= size + 2 ? size : 2 * size + 2 - frame;
        }
        case "SCROLL_LEFT" -> offset = (int) Math.floorMod(tick, size);
        case "SCROLL_RIGHT" -> offset = (int) Math.floorMod(-tick, size);
        case "SCROLL_BOUNCE" -> {
            if (size > 1) {
                int period = 2 * (size - 1);
                int frame = (int) Math.floorMod(tick, period);
                offset = frame < size ? frame : period - frame;
            }
        }
        default -> throw new IllegalArgumentException("Unknown animation type " + type);
        }
        var spans = new ArrayList<Text.Span>();
        var content = new StringBuilder();
        Text.Style style = null;
        for (int i = 0; i < length; i++) {
            var glyph = glyphs.get((offset + i) % size);
            if (style != null && !style.equals(glyph.style())) {
                spans.add(new Text.Span(content.toString(), style));
                content.setLength(0);
            }
            style = glyph.style();
            content.appendCodePoint(glyph.codepoint());
        }
        if (style != null && content.length() > 0) {
            spans.add(new Text.Span(content.toString(), style));
        }
        return new Text(spans);
    }
}
