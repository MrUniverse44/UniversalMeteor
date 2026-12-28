package me.blueslime.meteor.actions.animation;

import java.util.*;

/** Pure immutable frame timeline. Tick-oriented APIs use ticks, not inferred wall-clock periods. */
public record Animation<T>(
    Mode mode,
    List<Frame<T>> frames
) {
    public enum Mode {
        ONCE,
        LOOP,
        PING_PONG
    }

    public record Frame<T>(
        T value,
        long ticks
    ) {
        public Frame {
            Objects.requireNonNull(value);
            if (ticks < 1 || ticks > 12000) {
                throw new IllegalArgumentException("Frame duration");
            }
        }
    }

    public Animation {
        Objects.requireNonNull(mode);
        frames = List.copyOf(frames);
        if (frames.isEmpty() || frames.size() > 1024) {
            throw new IllegalArgumentException("Frame count");
        }
    }

    public record Cursor(
        int index,
        int direction,
        boolean finished
    ) {
        public Cursor {
            if (index < 0 || direction != 1 && direction != -1) {
                throw new IllegalArgumentException("cursor");
            }
        }

        public static Cursor start() {
            return new Cursor(0, 1, false);
        }
    }

    public Cursor advance(Cursor cursor) {
        if (cursor.index >= frames.size()) {
            throw new IllegalArgumentException("Cursor outside timeline");
        }
        if (cursor.finished) {
            return cursor;
        }
        int last = frames.size() - 1, next = cursor.index + cursor.direction;
        if (mode == Mode.ONCE) {
            return next > last ? new Cursor(last, 1, true) : new Cursor(next, 1, false);
        }
        if (mode == Mode.LOOP) {
            return new Cursor(next > last ? 0 : next, 1, false);
        }
        if (last == 0) {
            return Cursor.start();
        }
        if (next > last) {
            return new Cursor(last - 1, -1, false);
        }
        if (next < 0) {
            return new Cursor(1, 1, false);
        }
        return new Cursor(next, cursor.direction, false);
    }
}
