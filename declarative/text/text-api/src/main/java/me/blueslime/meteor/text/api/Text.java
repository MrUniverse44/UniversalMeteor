package me.blueslime.meteor.text.api;

import java.util.*;

/** Flat immutable styled spans. No platform objects, I/O, or executable markup. */
public record Text(
    List<Span> spans
) {
    public enum Decoration {
        BOLD,
        ITALIC,
        UNDERLINED,
        STRIKETHROUGH,
        OBFUSCATED
    }

    public record Style(
        Integer rgb,
        Set<Decoration> decorations
    ) {
        public Style {
            if (rgb != null && (rgb < 0 || rgb > 0xFFFFFF)) {
                throw new IllegalArgumentException("Invalid RGB");
            }
            decorations = Set.copyOf(decorations);
        }

        public static Style plain() {
            return new Style(null, Set.of());
        }

        public Style color(int rgb) {
            return new Style(rgb, decorations);
        }

        public Style decorate(Decoration value) {
            var s = EnumSet.noneOf(Decoration.class);
            s.addAll(decorations);
            s.add(value);
            return new Style(rgb, s);
        }
    }

    public record Span(
        String content,
        Style style
    ) {
        public Span {
            Objects.requireNonNull(content);
            Objects.requireNonNull(style);
        }
    }

    public Text {
        spans = List.copyOf(spans);
        if (spans.size() > 32768
            || spans.stream().mapToLong(s -> s.content().length()).sum() > 65536) {
            throw new IllegalArgumentException("Text exceeds limits");
        }
    }

    public static Text plain(String s) {
        return new Text(List.of(new Span(s, Style.plain())));
    }

    public String plain() {
        var b = new StringBuilder();
        for (var span : spans) {
            b.append(span.content());
        }
        return b.toString();
    }

    public Text append(Text next) {
        var list = new ArrayList<>(spans);
        list.addAll(next.spans);
        return new Text(list);
    }

    public static Text gradient(String value, int start, int end, Style base) {
        base.color(start);
        base.color(end);
        if (value.length() > 32768) {
            throw new IllegalArgumentException("Gradient too long");
        }
        int[] points = value.codePoints().toArray();
        var spans = new ArrayList<Span>(points.length);
        for (int i = 0; i < points.length; i++) {
            double t = points.length <= 1 ? 0 : (double) i / (points.length - 1);
            int rgb = 0;
            for (int shift : new int[] { 16, 8, 0 }) {
                int a = (start >> shift) & 255, b = (end >> shift) & 255;
                rgb |= (int) Math.round(a + (b - a) * t) << shift;
            }
            spans.add(new Span(new String(Character.toChars(points[i])), base.color(rgb)));
        }
        return new Text(spans);
    }
}
