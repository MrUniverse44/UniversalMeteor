package me.blueslime.meteor.bukkit.ui;

import org.junit.jupiter.api.Test;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class GameplayAdmissionTest {
    @Test
    void sealWaitsForEveryAdmittedTransactionAndRejectsNewOnes() throws Exception {
        var gate = new GameplayAdmission();
        var first = gate.enter();
        var second = gate.enter();
        var drained = gate.seal().toCompletableFuture();
        assertFalse(drained.isDone());
        assertThrows(RejectedExecutionException.class, gate::enter);
        first.close();
        first.close();
        assertFalse(drained.isDone());
        second.close();
        drained.get(1, TimeUnit.SECONDS);
        assertTrue(gate.sealed());
        assertTrue(gate.seal().toCompletableFuture().isDone());
    }
}
