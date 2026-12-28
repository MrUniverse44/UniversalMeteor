package me.blueslime.meteor.bukkit.menus;

import me.blueslime.meteor.actions.api.ActionExecution;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MenuActionScopeTest {
    @Test
    void retirementCancelsStaleButDoesNotCancelIntentionalCloseContinuation() {
        var scope = new MenuActionScope();
        var own = UUID.randomUUID();
        var stale = UUID.randomUUID();
        var continuation = new Fake();
        var queued = new Fake();
        scope.track(own, continuation);
        scope.track(stale, queued);
        scope.retire(own);
        assertFalse(continuation.cancelled);
        assertTrue(queued.cancelled);
        var late = new Fake();
        scope.track(UUID.randomUUID(), late);
        assertTrue(late.cancelled);
        var synchronousContinuation = new Fake();
        scope.track(own, synchronousContinuation);
        assertFalse(synchronousContinuation.cancelled);
    }

    @Test
    void externalCloseCancelsAllAndCompletedEffectsHaveRetired() {
        var scope = new MenuActionScope();
        var completed = new Fake();
        var pending = new Fake();
        scope.track(UUID.randomUUID(), completed);
        scope.track(UUID.randomUUID(), pending);
        completed.result.complete(
            new ActionExecution.Outcome(
                ActionExecution.State.COMPLETED,
                1,
                0,
                Optional.empty()
            )
        );
        scope.retire(null);
        assertFalse(completed.cancelled);
        assertTrue(pending.cancelled);
    }

    private static final class Fake implements ActionExecution {
        final CompletableFuture<Outcome> result = new CompletableFuture<>();
        boolean cancelled;

        public CompletionStage<Outcome> result() {
            return result;
        }

        public boolean cancel() {
            cancelled = true;
            return result.complete(new Outcome(State.CANCELLED, 0, 0, Optional.empty()));
        }
    }
}
