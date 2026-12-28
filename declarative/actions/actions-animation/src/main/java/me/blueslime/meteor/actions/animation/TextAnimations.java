package me.blueslime.meteor.actions.animation;

import java.util.*;

/** Unicode code-point-safe rotations, scrolling and typing frames. */
public final class TextAnimations {
    private TextAnimations() {}

    public static List<String> rotate(String text, int step) {
        int[] cps = points(text);
        if (step < 1 || step > cps.length) {
            throw new IllegalArgumentException("step");
        }
        var frames = new ArrayList<String>();
        for (int start = 0; start < cps.length; start += step) {
            int[] copy = new int[cps.length];
            for (int i = 0; i < copy.length; i++) {
                copy[i] = cps[(start + i) % cps.length];
            }
            frames.add(new String(copy, 0, copy.length));
        }
        return List.copyOf(frames);
    }

    public static List<String> scroll(String text, int width, boolean right, boolean bounce) {
        int[] cps = points(text);
        if (width < 1 || width > cps.length) {
            throw new IllegalArgumentException("width");
        }
        var frames = new ArrayList<String>();
        for (int start = 0; start <= cps.length - width; start++) {
            frames.add(new String(cps, start, width));
        }
        if (right) {
            Collections.reverse(frames);
        }
        if (bounce) {
            for (int i = frames.size() - 2; i > 0; i--) {
                frames.add(frames.get(i));
            }
        }
        return List.copyOf(frames);
    }

    public static List<String> type(String text, boolean erase) {
        int[] cps = points(text);
        var frames = new ArrayList<String>();
        frames.add("");
        for (int i = 1; i <= cps.length; i++) {
            frames.add(new String(cps, 0, i));
        }
        if (erase) {
            for (int i = cps.length - 1; i > 0; i--) {
                frames.add(new String(cps, 0, i));
            }
        }
        return List.copyOf(frames);
    }

    private static int[] points(String text) {
        int[] cps = Objects.requireNonNull(text).codePoints().toArray();
        if (cps.length < 1 || cps.length > 512) {
            throw new IllegalArgumentException("Animation text length");
        }
        return cps;
    }
}
