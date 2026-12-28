package me.blueslime.meteor.actions.animation;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AnimationTest {
    @Test
    void pingPongDoesNotDuplicateEndpoints() {
        var animation = new Animation<>(
            Animation.Mode.PING_PONG,
            List.of(
                new Animation.Frame<>("a", 1),
                new Animation.Frame<>("b", 2),
                new Animation.Frame<>("c", 1)
            )
        );
        var cursor = Animation.Cursor.start();
        var seen = new ArrayList<String>();
        for (int i = 0; i < 7; i++) {
            seen.add(animation.frames().get(cursor.index()).value());
            cursor = animation.advance(cursor);
        }
        assertEquals(List.of("a", "b", "c", "b", "a", "b", "c"), seen);
    }

    @Test
    void unicodeTextFrames() {
        assertEquals(List.of("😀a", "a😀"), TextAnimations.rotate("😀a", 1));
        assertEquals(List.of("a😀", "😀b"), TextAnimations.scroll("a😀b", 2, false, false));
        assertEquals(List.of("", "😀", "😀a", "😀"), TextAnimations.type("😀a", true));
    }
}
