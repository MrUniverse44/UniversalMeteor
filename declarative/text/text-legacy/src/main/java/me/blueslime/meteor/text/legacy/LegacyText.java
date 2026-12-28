package me.blueslime.meteor.text.legacy;

import me.blueslime.meteor.text.api.*;
import me.blueslime.meteor.text.api.Text.*;
import java.util.*;

/** Supports &/§ legacy codes and &#RRGGBB / §x§R§R§G§G§B§B. */
public final class LegacyText implements TextRenderer<String> {
    private static final String CODES = "0123456789abcdef";
    private static final int[] COLORS = {
        0, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA, 0x555555, 0x5555FF,
        0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF
    };
    private static final String DECORATIONS = "lonmk";
    private final boolean rgb;

    public LegacyText(boolean rgb) {
        this.rgb = rgb;
    }

    public static Text parse(String input) {
        Objects.requireNonNull(input);
        if (input.length() > 65536) {
            throw new IllegalArgumentException("Legacy source too long");
        }
        List<Span> spans = new ArrayList<>();
        StringBuilder b = new StringBuilder();
        Style style = Style.plain();
        for (int i = 0; i < input.length(); i++) {
            char c = input.charAt(i);
            if ((c == '&' || c == '§') && i + 1 < input.length()) {
                char n = Character.toLowerCase(input.charAt(i + 1));
                Style next = null;
                int consumed = 1;
                if (c == '&' && n == '&') {
                    b.append('&');
                    i++;
                    continue;
                }
                int color = CODES.indexOf(n), decoration = DECORATIONS.indexOf(n);
                if (color >= 0) {
                    next = new Style(COLORS[color], Set.of());
                } else if (decoration >= 0) {
                    next = style.decorate(Decoration.values()[decoration]);
                } else if (n == 'r') {
                    next = Style.plain();
                } else if (n == '#'
                    && i + 7 < input.length()
                    && input.substring(i + 2, i + 8).matches("[0-9a-fA-F]{6}")) {
                    next = new Style(Integer.parseInt(input.substring(i + 2, i + 8), 16), Set.of());
                    consumed = 7;
                } else if (n == 'x' && i + 13 < input.length()) {
                    StringBuilder hex = new StringBuilder();
                    for (int k = 0; k < 6; k++) {
                        int at = i + 2 + k * 2;
                        if (input.charAt(at) != c
                            || Character.digit(input.charAt(at + 1), 16) < 0) {
                            hex.setLength(0);
                            break;
                        }
                        hex.append(input.charAt(at + 1));
                    }
                    if (hex.length() == 6) {
                        next = new Style(Integer.parseInt(hex.toString(), 16), Set.of());
                        consumed = 13;
                    }
                }
                if (next != null) {
                    if (!b.isEmpty()) {
                        spans.add(new Span(b.toString(), style));
                        b.setLength(0);
                    }
                    style = next;
                    i += consumed;
                    continue;
                }
            }
            b.append(c);
        }
        if (!b.isEmpty()) {
            spans.add(new Span(b.toString(), style));
        }
        return new Text(spans);
    }

    @Override
    public String render(Text text) {
        StringBuilder b = new StringBuilder();
        Style previous = Style.plain();
        for (var span : text.spans()) {
            var style = span.style();
            if (!style.equals(previous)) {
                b.append("§r");
                if (style.rgb() != null) {
                    int color = style.rgb(), code = nearest(color);
                    if (!rgb || COLORS[code] == color) {
                        b.append('§').append(CODES.charAt(code));
                    } else {
                        b.append("§x");
                        for (char h : String.format(Locale.ROOT, "%06x", color).toCharArray()) {
                            b.append('§').append(h);
                        }
                    }
                }
                for (var decoration : Decoration.values()) {
                    if (style.decorations().contains(decoration)) {
                        b.append('§').append(DECORATIONS.charAt(decoration.ordinal()));
                    }
                }
                previous = style;
            }
            // A literal section sign can inject formatting into legacy clients. Remove it.
            b.append(span.content().replace('§', '\uFFFD'));
        }
        return b.toString();
    }

    private int nearest(int rgb) {
        int best = 0, min = Integer.MAX_VALUE;
        for (int i = 0; i < COLORS.length; i++) {
            int distance = 0;
            for (int shift : new int[] { 0, 8, 16 }) {
                int d = ((rgb >> shift) & 255) - ((COLORS[i] >> shift) & 255);
                distance += d * d;
            }
            if (distance < min) {
                min = distance;
                best = i;
            }
        }
        return best;
    }
}
