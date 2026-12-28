package me.blueslime.meteor.bukkit.menus;

import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuSessionsTest {
    private final UUID viewer = UUID.randomUUID();
    private final MenuSessions<Object> sessions = new MenuSessions<>();

    private Object open() {
        Object old = new Object();
        assertTrue(
            sessions.finish(sessions.begin(viewer, old).orElseThrow(), true, false).accepted()
        );
        return old;
    }

    @Test
    void deniedNativeOpenRetainsActualPreviousEvenWithSynchronousClose() {
        Object old = open(), candidate = new Object();
        var attempt = sessions.begin(viewer, candidate).orElseThrow();
        assertTrue(sessions.nativeClosed(viewer, old).isEmpty());
        assertSame(old, sessions.current(viewer).orElseThrow());
        var transition = sessions.finish(attempt, false, true);
        assertFalse(transition.accepted());
        assertNull(transition.closed());
        assertNull(transition.opened());
        assertSame(old, sessions.current(viewer).orElseThrow());
    }

    @Test
    void acceptedOpenClosesPreviousExactlyOnceAndIgnoresLateClose() {
        Object old = open(), candidate = new Object();
        var attempt = sessions.begin(viewer, candidate).orElseThrow();
        assertTrue(sessions.nativeClosed(viewer, old).isEmpty());
        var transition = sessions.finish(attempt, true, false);
        assertSame(old, transition.closed());
        assertSame(candidate, transition.opened());
        assertTrue(transition.accepted());
        assertTrue(sessions.nativeClosed(viewer, old).isEmpty());
        assertSame(candidate, sessions.nativeClosed(viewer, candidate).orElseThrow());
        assertTrue(sessions.nativeClosed(viewer, candidate).isEmpty());
        assertTrue(sessions.isEmpty());
    }

    @Test
    void unrelatedNativeTopClosesPreviousButNeverPublishesCandidate() {
        Object old = open();
        var attempt = sessions.begin(viewer, new Object()).orElseThrow();
        var result = sessions.finish(attempt, false, false);
        assertSame(old, result.closed());
        assertNull(result.opened());
        assertTrue(sessions.isEmpty());
    }

    @Test
    void reentrantOpenRejectedAndRetiredAttemptCannotResurrect() {
        open();
        var attempt = sessions.begin(viewer, new Object()).orElseThrow();
        assertTrue(sessions.begin(viewer, new Object()).isEmpty());
        sessions.retire(viewer);
        assertFalse(sessions.finish(attempt, true, false).accepted());
        assertTrue(sessions.isEmpty());
    }
}
