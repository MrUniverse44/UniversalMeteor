package me.blueslime.meteor.minecraft.skins.runtime;

import me.blueslime.meteor.text.api.Text;
import java.io.*;
import java.util.*;
import javax.imageio.ImageIO;

/** Converts supplied vanilla-skin PNG into eight colored lines. No network access. */
public final class SkinHeadArt {
    private SkinHeadArt() {}

    public record Variants(
        List<Text> base,
        List<Text> withHat
    ) {
        public Variants {
            base = List.copyOf(base);
            withHat = List.copyOf(withHat);
        }

        public List<Text> select(boolean hat) {
            return hat ? withHat : base;
        }
    }

    public static List<Text> render(byte[] png, boolean withHat) throws IOException {
        return renderBoth(png).select(withHat);
    }

    /**
     * One bounded PNG decode for both overlay variants. Identical lines may share immutable text.
     */
    public static Variants renderBoth(byte[] png) throws IOException {
        if (png.length < 8
            || png.length > 262144
            || png[0] != (byte) 0x89
            || png[1] != 80
            || png[2] != 78
            || png[3] != 71) {
            throw new IllegalArgumentException("Expected bounded PNG");
        }
        try (var in = ImageIO.createImageInputStream(new ByteArrayInputStream(png))) {
            var readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw new IOException("Invalid image");
            }
            var reader = readers.next();
            try {
                reader.setInput(in, true, true);
                int w = reader.getWidth(0), h = reader.getHeight(0);
                if (w != 64 || h != 32 && h != 64) {
                    throw new IllegalArgumentException("Vanilla skin dimensions required");
                }
                var image = reader.read(0);
                var baseLines = new ArrayList<Text>(8);
                var hatLines = new ArrayList<Text>(8);
                for (int y = 0; y < 8; y++) {
                    var baseSpans = new ArrayList<Text.Span>(8);
                    var hatSpans = new ArrayList<Text.Span>(8);
                    boolean changed = false;
                    for (int x = 0; x < 8; x++) {
                        int base = image.getRGB(8 + x, 8 + y), hat = image.getRGB(40 + x, 8 + y);
                        int rgb = base & 0xffffff, mixed = blend(base, hat);
                        var span = new Text.Span("█", Text.Style.plain().color(rgb));
                        baseSpans.add(span);
                        hatSpans.add(
                            mixed == rgb
                                ? span
                                : new Text.Span("█", Text.Style.plain().color(mixed))
                        );
                        changed |= mixed != rgb;
                    }
                    var line = new Text(baseSpans);
                    baseLines.add(line);
                    hatLines.add(changed ? new Text(hatSpans) : line);
                }
                return new Variants(baseLines, hatLines);
            } finally {
                reader.dispose();
            }
        }
    }

    private static int blend(int base, int top) {
        int a = top >>> 24, other = 255 - a, rgb = 0;
        for (int shift : new int[] { 16, 8, 0 }) {
            rgb |= ((((base >>> shift) & 255) * other + ((top >>> shift) & 255) * a + 127) / 255) << shift;
        }
        return rgb;
    }
}
