package me.blueslime.meteor.color;

import me.blueslime.meteor.text.api.Text;
import java.util.*;

/**
 * Legacy color-api façade for trusted configured text. Bounded, Unicode-safe. Convert to neutral
 * Text for v4 rendering. Interactive metadata is not included in neutral Text.
 */
@Deprecated
public class UniversalColorParser {
    private static final int MAX_INPUT = 32768,
        MAX_SPANS = 8192,
        MAX_GRADIENT = 4096,
        MAX_DEPTH = 16;

    public enum ClickAction {
        RUN_COMMAND,
        COPY_TO_CLIPBOARD,
        SUGGEST_COMMAND,
        OPEN_URL
    }

    public static class Segment {
        public final String text;
        public final Color color;
        public final boolean gradient, bold, italic, underlined, strikethrough, obfuscated;
        public final ClickAction clickAction;
        public final String clickValue, hoverValue;

        public Segment(
            String text,
            Color color,
            boolean gradient,
            boolean bold,
            boolean italic,
            boolean underlined,
            boolean strikethrough,
            boolean obfuscated,
            ClickAction clickAction,
            String clickValue,
            String hoverValue
        ) {
            this.text = text;
            this.color = color;
            this.gradient = gradient;
            this.bold = bold;
            this.italic = italic;
            this.underlined = underlined;
            this.strikethrough = strikethrough;
            this.obfuscated = obfuscated;
            this.clickAction = clickAction;
            this.clickValue = clickValue;
            this.hoverValue = hoverValue;
        }

        public Segment(
            String t,
            Color c,
            boolean g,
            boolean b,
            boolean i,
            boolean u,
            boolean s,
            boolean o
        ) {
            this(t, c, g, b, i, u, s, o, null, null, null);
        }

        public Segment(String t, Color c, boolean b, boolean i, boolean u, boolean s, boolean o) {
            this(t, c, false, b, i, u, s, o);
        }

        public Segment(String t, Color c) {
            this(t, c, false, false, false, false, false, false);
        }

        @Override
        public String toString() {
            String base = "[%s %s]%s"
                .formatted(
                    color == null ? "null" : color.toHex(),
                    (bold ? "B" : "")
                        + (italic ? "I" : "")
                        + (underlined ? "U" : "")
                        + (strikethrough ? "S" : ""),
                    Objects.requireNonNullElse(text, "")
                );
            return clickAction != null || hoverValue != null
                ? base + " {click=" + clickAction + ", hover=" + (hoverValue != null) + "}"
                : base;
        }
    }

    public record Color(
        int r,
        int g,
        int b
    ) {
        public Color {
            if (r < 0 || r > 255 || g < 0 || g > 255 || b < 0 || b > 255) {
                throw new IllegalArgumentException("RGB outside byte range");
            }
        }

        public static Color fromHex(String hex) {
            String h = Objects.requireNonNull(hex).replace("#", "");
            if (h.length() == 3) {
                h = ""
                    + h.charAt(0)
                    + h.charAt(0)
                    + h.charAt(1)
                    + h.charAt(1)
                    + h.charAt(2)
                    + h.charAt(2);
            }
            if (!h.matches("[0-9a-fA-F]{6}")) {
                throw new IllegalArgumentException("Invalid hex color: " + hex);
            }
            return fromRgb(Integer.parseInt(h, 16));
        }

        public String toHex() {
            return "#%02x%02x%02x".formatted(r, g, b);
        }

        private int rgb() {
            return r << 16 | g << 8 | b;
        }
    }

    private static Color fromRgb(int rgb) {
        return new Color(rgb >>> 16 & 255, rgb >>> 8 & 255, rgb & 255);
    }

    private static final String CODES = "0123456789abcdef";
    private static final int[] COLORS = {
        0, 0x0000aa, 0x00aa00, 0x00aaaa, 0xaa0000, 0xaa00aa, 0xffaa00, 0xaaaaaa, 0x555555, 0x5555ff,
        0x55ff55, 0x55ffff, 0xff5555, 0xff55ff, 0xffff55, 0xffffff
    };
    private static final Map<String, Character> NAMES = Map.ofEntries(
        Map.entry("black", '0'),
        Map.entry("dark_blue", '1'),
        Map.entry("dark_green", '2'),
        Map.entry("darkgreen", '2'),
        Map.entry("dark_aqua", '3'),
        Map.entry("dark_red", '4'),
        Map.entry("darkred", '4'),
        Map.entry("dark_purple", '5'),
        Map.entry("gold", '6'),
        Map.entry("gray", '7'),
        Map.entry("dark_gray", '8'),
        Map.entry("blue", '9'),
        Map.entry("green", 'a'),
        Map.entry("aqua", 'b'),
        Map.entry("red", 'c'),
        Map.entry("light_purple", 'd'),
        Map.entry("yellow", 'e'),
        Map.entry("white", 'f')
    );
    private static final Map<String, Character> STYLE = Map.ofEntries(
        Map.entry("b", 'l'),
        Map.entry("bold", 'l'),
        Map.entry("i", 'o'),
        Map.entry("italic", 'o'),
        Map.entry("u", 'n'),
        Map.entry("underline", 'n'),
        Map.entry("s", 'm'),
        Map.entry("strikethrough", 'm'),
        Map.entry("obf", 'k'),
        Map.entry("obfuscated", 'k')
    );

    private record State(
        Color color,
        EnumSet<Text.Decoration> decorations
    ) {
        static State plain() {
            return new State(null, EnumSet.noneOf(Text.Decoration.class));
        }

        State color(Color c, boolean reset) {
            return new State(
                c,
                reset ? EnumSet.noneOf(Text.Decoration.class) : decorations.clone()
            );
        }

        State decorate(char code) {
            var next = decorations.clone();
            next.add(
                switch (code) {
                case 'l' -> Text.Decoration.BOLD;
                case 'o' -> Text.Decoration.ITALIC;
                case 'n' -> Text.Decoration.UNDERLINED;
                case 'm' -> Text.Decoration.STRIKETHROUGH;
                case 'k' -> Text.Decoration.OBFUSCATED;
                default -> throw new IllegalArgumentException("Style");
                }
            );
            return new State(color, next);
        }

        Segment span(String text) {
            return new Segment(
                text,
                color,
                false,
                decorations.contains(Text.Decoration.BOLD),
                decorations.contains(Text.Decoration.ITALIC),
                decorations.contains(Text.Decoration.UNDERLINED),
                decorations.contains(Text.Decoration.STRIKETHROUGH),
                decorations.contains(Text.Decoration.OBFUSCATED),
                null,
                null,
                null
            );
        }
    }

    private static final class Budget {
        int spans;

        void add() {
            if (++spans > MAX_SPANS) {
                throw new IllegalArgumentException("Legacy text span limit");
            }
        }
    }

    public static List<Segment> parse(String input) {
        Objects.requireNonNull(input);
        if (input.length() > MAX_INPUT) {
            throw new IllegalArgumentException("Legacy text input limit");
        }
        return parse(input, 0, new Budget());
    }

    private static List<Segment> parse(String in, int depth, Budget budget) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("Legacy tag nesting limit");
        }
        List<Segment> out = new ArrayList<>();
        var literal = new StringBuilder();
        State state = State.plain();
        for (int p = 0; p < in.length();) {
            char ch = in.charAt(p);
            if ((ch == '&' || ch == '§') && p + 1 < in.length()) {
                char n = Character.toLowerCase(in.charAt(p + 1));
                if (ch == '&' && in.charAt(p + 1) == '&') {
                    literal.append('&');
                    p += 2;
                    continue;
                }
                Color rgb = null;
                int consumed = 0;
                if (n == '#') {
                    int q = p + 2;
                    while (q < in.length() && q < p + 8 && hex(in.charAt(q))) {
                        q++;
                    }
                    int len = q - p - 2;
                    if (len == 3 || len == 6) {
                        rgb = Color.fromHex(in.substring(p + 2, q));
                        consumed = q - p;
                    }
                } else if (n == 'x') {
                    int q = p + 2;
                    var h = new StringBuilder();
                    if (q < in.length() && in.charAt(q) == ch) {
                        while (h.length() < 6
                            && q + 1 < in.length()
                            && in.charAt(q) == ch
                            && hex(in.charAt(q + 1))) {
                            h.append(in.charAt(q + 1));
                            q += 2;
                        }
                    } else {
                        while (h.length() < 6 && q < in.length() && hex(in.charAt(q))) {
                            h.append(in.charAt(q++));
                        }
                    }
                    if (h.length() == 6) {
                        rgb = Color.fromHex(h.toString());
                        consumed = q - p;
                    }
                }
                if (ch == '&' && rgb == null) {
                    int q = p + 1;
                    while (q < in.length()
                        && q - p <= 32
                        && (Character.isLetter(in.charAt(q))
                            || in.charAt(q) == '_'
                            || in.charAt(q) == '-')) {
                        q++;
                    }
                    if (q < in.length() && in.charAt(q) == '&') {
                        var named = NAMES.get(in.substring(p + 1, q).toLowerCase(Locale.ROOT));
                        if (named != null) {
                            rgb = legacy(named);
                            consumed = q - p + 1;
                        }
                    }
                }
                if (rgb != null) {
                    flush(out, literal, state, budget);
                    state = state.color(rgb, false);
                    p += consumed;
                    continue;
                }
                if (CODES.indexOf(n) >= 0) {
                    flush(out, literal, state, budget);
                    state = state.color(legacy(n), true);
                    p += 2;
                    continue;
                }
                if ("klmno".indexOf(n) >= 0) {
                    flush(out, literal, state, budget);
                    state = state.decorate(n);
                    p += 2;
                    continue;
                }
                if (n == 'r') {
                    flush(out, literal, state, budget);
                    state = State.plain();
                    p += 2;
                    continue;
                }
            }
            if (ch == '<') {
                int end = tagEnd(in, p + 1);
                if (end >= 0 && end - p < 4096) {
                    String tag = in.substring(p + 1, end), lower = tag.toLowerCase(Locale.ROOT);
                    String family = lower.contains(":") ? lower.substring(0, lower.indexOf(':')) : lower;
                    boolean named = NAMES.containsKey(family),
                        style = STYLE.containsKey(family),
                        rgb = family.startsWith("#")
                            && family.substring(1)
                                .matches("[0-9a-f]{3}|[0-9a-f]{6}");
                    boolean gradient = family.equals("gradient"),
                        rainbow = family.equals("rainbow"),
                        hover = family.equals("hover"),
                        click = family.equals("click"),
                        reset = family.equals("reset") || family.equals("r");
                    if (named || style || rgb || gradient || rainbow || hover || click || reset) {
                        if (reset) {
                            flush(out, literal, state, budget);
                            state = State.plain();
                            p = end + 1;
                            continue;
                        }
                        int closeStart = indexOfIgnore(in, "</" + (rgb ? "#" : family), end + 1);
                        int closeEnd = closeStart < 0 ? -1 : tagEnd(in, closeStart + 2);
                        if (closeStart >= 0 && closeEnd < 0) {
                            closeStart = -1;
                        }
                        String body = in.substring(end + 1, closeStart < 0 ? in.length() : closeStart);
                        String close = closeStart < 0 ? "" : in.substring(closeStart + 2, closeEnd);
                        try {
                            List<Segment> inner = parse(body, depth + 1, budget);
                            List<Segment> transformed = new ArrayList<>();
                            if (gradient || rainbow) {
                                List<Color> stops = new ArrayList<>();
                                if (gradient) {
                                    if (tag.indexOf(':') < 0) {
                                        throw new IllegalArgumentException(
                                            "Gradient requires color"
                                        );
                                    }
                                    for (String stop : tag.substring(tag.indexOf(':') + 1).split("[,;|:]")) {
                                        stops.add(Color.fromHex(stop.strip()));
                                    }
                                    if (close.indexOf(':') >= 0) {
                                        Color last = Color.fromHex(
                                            close.substring(close.indexOf(':') + 1)
                                        );
                                        if (stops.isEmpty() || !stops.getLast().equals(last)) {
                                            stops.add(last);
                                        }
                                    }
                                    if (stops.isEmpty() || stops.size() > 32) {
                                        throw new IllegalArgumentException("Gradient stops");
                                    }
                                }
                                int count = inner.stream()
                                    .mapToInt(
                                        s -> s.text.codePointCount(
                                            0,
                                            s.text.length()
                                        )
                                    )
                                    .sum();
                                if (count > MAX_GRADIENT) {
                                    throw new IllegalArgumentException("Gradient expansion limit");
                                }
                                int pos = 0;
                                for (var s : inner) {
                                    for (int cp : s.text.codePoints().toArray()) {
                                        Color c = rainbow
                                            ? fromRgb(
                                                java.awt.Color.HSBtoRGB(
                                                    (float) pos
                                                        / Math.max(
                                                            1,
                                                            count - 1
                                                        ),
                                                    1,
                                                    1
                                                )
                                            )
                                            : gradient(
                                                stops,
                                                pos,
                                                Math.max(1, count - 1)
                                            );
                                        transformed.add(
                                            override(
                                                s,
                                                new String(Character.toChars(cp)),
                                                state,
                                                c,
                                                null,
                                                null,
                                                null,
                                                null,
                                                true
                                            )
                                        );
                                        pos++;
                                        budget.add();
                                    }
                                }
                            } else {
                                Color color = rgb
                                    ? Color.fromHex(tag)
                                    : named ? legacy(NAMES.get(family)) : null;
                                Character decoration = style ? STYLE.get(family) : null;
                                ClickAction action = null;
                                String value = null, hoverValue = null;
                                if (click) {
                                    String[] parts = tag.split(":", 3);
                                    if (parts.length != 3) {
                                        throw new IllegalArgumentException("Click syntax");
                                    }
                                    action = ClickAction.valueOf(parts[1].toUpperCase(Locale.ROOT));
                                    value = unquote(parts[2]);
                                    validateClick(action, value);
                                }
                                if (hover) {
                                    int colon = tag.indexOf(':');
                                    if (colon < 0) {
                                        throw new IllegalArgumentException("Hover syntax");
                                    }
                                    hoverValue = unquote(tag.substring(colon + 1));
                                    if (hoverValue.length() > 2048) {
                                        throw new IllegalArgumentException("Hover limit");
                                    }
                                }
                                for (var s : inner) {
                                    transformed.add(
                                        override(
                                            s,
                                            s.text,
                                            state,
                                            color,
                                            decoration,
                                            action,
                                            value,
                                            hoverValue,
                                            s.gradient
                                        )
                                    );
                                    budget.add();
                                }
                            }
                            flush(out, literal, state, budget);
                            out.addAll(transformed);
                            p = closeStart < 0 ? in.length() : closeEnd + 1;
                            continue;
                        } catch (IllegalArgumentException bad) {
                            throw bad;
                        }
                    }
                }
            }
            literal.append(ch);
            p++;
        }
        flush(out, literal, state, budget);
        return merge(out);
    }

    private static void flush(
        List<Segment> out,
        StringBuilder literal,
        State state,
        Budget budget
    ) {
        if (!literal.isEmpty()) {
            budget.add();
            out.add(state.span(literal.toString()));
            literal.setLength(0);
        }
    }

    private static boolean hex(char c) {
        return Character.digit(c, 16) >= 0;
    }

    private static Color legacy(char code) {
        return fromRgb(COLORS[CODES.indexOf(code)]);
    }

    private static int indexOfIgnore(String in, String needle, int from) {
        for (int p = from; p <= in.length() - needle.length(); p++) {
            if (in.regionMatches(true, p, needle, 0, needle.length())) {
                return p;
            }
        }
        return -1;
    }

    private static int tagEnd(String in, int at) {
        char quote = 0;
        for (int i = at; i < in.length() && i - at < 4096; i++) {
            char c = in.charAt(i);
            if (quote == 0 && (c == '\'' || c == '"')) {
                quote = c;
            } else if (c == quote) {
                quote = 0;
            } else if (quote == 0 && c == '>') {
                return i;
            }
        }
        return -1;
    }

    private static String unquote(String v) {
        if (v.length() >= 2
            && (v.charAt(0) == '\'' || v.charAt(0) == '"')
            && v.charAt(0) == v.charAt(v.length() - 1)) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    static void validateClick(ClickAction action, String value) {
        if (value.isEmpty()
            || value.length() > 2048
            || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException("Invalid click value");
        }
        if (action == ClickAction.OPEN_URL) {
            var uri = java.net.URI.create(value);
            if (!("https".equalsIgnoreCase(uri.getScheme())
                || "http".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null) {
                throw new IllegalArgumentException("Click URL must be HTTP(S)");
            }
        }
    }

    private static Color gradient(List<Color> stops, int pos, int max) {
        if (stops.size() == 1) {
            return stops.getFirst();
        }
        double scaled = (double) pos / max * (stops.size() - 1);
        int left = Math.min((int) Math.floor(scaled), stops.size() - 2);
        double t = scaled - left;
        Color a = stops.get(left), b = stops.get(left + 1);
        return new Color(
            (int) Math.round(a.r + (b.r - a.r) * t),
            (int) Math.round(a.g + (b.g - a.g) * t),
            (int) Math.round(a.b + (b.b - a.b) * t)
        );
    }

    private static Segment override(
        Segment s,
        String text,
        State state,
        Color color,
        Character decoration,
        ClickAction action,
        String value,
        String hover,
        boolean gradient
    ) {
        var d = state.decorations.clone();
        if (decoration != null) {
            d.addAll(State.plain().decorate(decoration).decorations);
        }
        return new Segment(
            text,
            color == null ? s.color : color,
            gradient,
            s.bold || d.contains(Text.Decoration.BOLD),
            s.italic || d.contains(Text.Decoration.ITALIC),
            s.underlined || d.contains(Text.Decoration.UNDERLINED),
            s.strikethrough || d.contains(Text.Decoration.STRIKETHROUGH),
            s.obfuscated || d.contains(Text.Decoration.OBFUSCATED),
            action == null ? s.clickAction : action,
            action == null ? s.clickValue : value,
            hover == null ? s.hoverValue : hover
        );
    }

    private static List<Segment> merge(List<Segment> in) {
        List<Segment> out = new ArrayList<>();
        for (var s : in) {
            if (!out.isEmpty()) {
                var a = out.getLast();
                if (Objects.equals(a.color, s.color)
                    && a.gradient == s.gradient
                    && a.bold == s.bold
                    && a.italic == s.italic
                    && a.underlined == s.underlined
                    && a.strikethrough == s.strikethrough
                    && a.obfuscated == s.obfuscated
                    && a.clickAction == s.clickAction
                    && Objects.equals(a.clickValue, s.clickValue)
                    && Objects.equals(a.hoverValue, s.hoverValue)) {
                    out.set(
                        out.size() - 1,
                        new Segment(
                            a.text + s.text,
                            a.color,
                            a.gradient,
                            a.bold,
                            a.italic,
                            a.underlined,
                            a.strikethrough,
                            a.obfuscated,
                            a.clickAction,
                            a.clickValue,
                            a.hoverValue
                        )
                    );
                    continue;
                }
            }
            out.add(s);
        }
        return out;
    }

    public static String stripColor(String message) {
        var out = new StringBuilder();
        parse(message).forEach(s -> out.append(Objects.requireNonNullElse(s.text, "")));
        return out.toString();
    }

    /**
     * Neutral v4 projection. Click/hover metadata intentionally stays in this compatibility
     * boundary.
     */
    public static Text toText(List<Segment> segments) {
        if (segments.size() > MAX_SPANS) {
            throw new IllegalArgumentException("Legacy segment limit");
        }
        var result = new ArrayList<Text.Span>();
        for (var s : segments) {
            var style = Text.Style.plain();
            if (s.color != null) {
                style = style.color(s.color.rgb());
            }
            if (s.bold) {
                style = style.decorate(Text.Decoration.BOLD);
            }
            if (s.italic) {
                style = style.decorate(Text.Decoration.ITALIC);
            }
            if (s.underlined) {
                style = style.decorate(Text.Decoration.UNDERLINED);
            }
            if (s.strikethrough) {
                style = style.decorate(Text.Decoration.STRIKETHROUGH);
            }
            if (s.obfuscated) {
                style = style.decorate(Text.Decoration.OBFUSCATED);
            }
            result.add(new Text.Span(Objects.requireNonNullElse(s.text, ""), style));
        }
        return new Text(result);
    }
}
