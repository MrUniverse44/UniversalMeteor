package me.blueslime.meteor.proxy.common;

import org.junit.jupiter.api.Test;
import java.time.Duration;
import java.util.concurrent.*;
import static org.junit.jupiter.api.Assertions.*;

class ProxyCallbackGateTest {
    @Test
    void concurrentNativeEventRetirement() {
        var gate = new ProxyCallbackGate();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var t = Thread.ofPlatform()
            .start(
                () -> gate.dispatch(
                    () -> {
                        entered.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException ex) {
                            throw new AssertionError(ex);
                        }
                    }
                )
            );
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            gate.seal();
            assertFalse(gate.dispatch(() -> fail("late")));
            assertFalse(gate.awaitIdle(Duration.ofMillis(10)));
            assertEquals(1, gate.outstanding());
        } catch (InterruptedException ex) {
            throw new AssertionError(ex);
        } finally {
            release.countDown();
            try {
                t.join(3000);
            } catch (InterruptedException ex) {
                throw new AssertionError(ex);
            }
        }
        assertDoesNotThrow(() -> assertTrue(gate.awaitIdle(Duration.ofSeconds(1))));
    }

    @Test
    void callbackCannotJoinItselfAndNativeNamesPreserved() {
        var gate = new ProxyCallbackGate();
        assertTrue(
            gate.dispatch(
                () -> assertThrows(
                    IllegalStateException.class,
                    () -> gate.awaitIdle(Duration.ZERO)
                )
            )
        );
        assertEquals("Lobby-East", new ProxyBackendEvent("Lobby-East", true).name());
    }
}
