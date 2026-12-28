package me.blueslime.meteor.container.api;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ServiceKeyTest {
    @Test
    void exactIdentityAndNormalization() {
        assertSame(ServiceKey.of(String.class), ServiceKey.of(String.class, null));
        assertEquals(ServiceKey.of(String.class), new ServiceKey<>(String.class, ""));
        assertNotEquals(ServiceKey.of(String.class, "A"), ServiceKey.of(String.class, "a"));
        assertNotEquals(ServiceKey.of(String.class), ServiceKey.of(CharSequence.class));
    }

    @Test
    void primitiveTokensAndTypeChecks() {
        assertEquals(42, ServiceKey.of(int.class).cast(42));
        assertThrows(ClassCastException.class, () -> ServiceKey.of(int.class).cast("42"));
        assertThrows(NullPointerException.class, () -> ServiceKey.of(String.class).cast(null));
        assertThrows(IllegalArgumentException.class, () -> ServiceKey.of(void.class));
    }
}
