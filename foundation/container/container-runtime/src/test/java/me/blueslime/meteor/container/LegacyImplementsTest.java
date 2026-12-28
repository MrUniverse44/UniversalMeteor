package me.blueslime.meteor.container;

import me.blueslime.meteor.container.api.ServiceResolutionException;
import me.blueslime.meteor.implementation.Implements;
import me.blueslime.meteor.implementation.Implementer;
import me.blueslime.meteor.implementation.data.*;
import me.blueslime.meteor.implementation.registration.RegistrationData;
import me.blueslime.meteor.implementation.service.*;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.ArrayList;

import static org.junit.jupiter.api.Assertions.*;

class LegacyImplementsTest {
    static final String ID = "v4-legacy-test";

    @Test
    void globalStaticMethodsAndPreviousValue() {
        var key = RegistrationData.fromData(String.class, ID);
        try {
            assertNull(Implements.setEntry(String.class, ID, "one"));
            assertEquals("one", Implements.fetch(String.class, ID));
            assertTrue(Implements.isImplemented(String.class, ID));
            assertEquals("one", Implements.setEntry(String.class, ID, "two"));
            assertEquals("two", new Implementer() {}.fetch(String.class, ID));
            Implements.unregister(key);
            assertFalse(Implements.isImplemented(String.class, ID));
        } finally {
            Implements.unregister(key);
        }
    }

    static class Dependency {}

    static class Consumer {
        final Dependency dependency;

        Consumer(@Implement Dependency dependency) {
            this.dependency = dependency;
        }

        @Implement(identifier = "test")
        String value;

        @Register(identifier = "result")
        String result() {
            return value;
        }
    }

    @Test
    void scopedLegacyConstructorAndFields() {
        var a = new Implements();
        var b = new Implements();
        a.update(String.class, "test", "local");
        var value = a.create(Consumer.class);
        assertSame(value.dependency, a.fetchClass(Dependency.class));
        assertNull(b.fetchClass(Dependency.class));
        assertEquals("local", a.fetchClass(String.class, "result", EmptyImplementAction.NULL));
        assertNotSame(value, a.create(Consumer.class));
        assertFalse(a.isImplementedClass(Consumer.class));
    }

    static class Nullable {
        @Implement
        Runnable missing;
    }

    @Test
    void nullAndInvokePolicy() {
        var legacy = new Implements();
        legacy.update(EmptyImplementAction.class, EmptyImplementAction.NULL);
        assertNull(legacy.resolve(Runnable.class, null));
        assertNull(legacy.create(Nullable.class).missing);
        legacy.update(EmptyImplementAction.class, EmptyImplementAction.INVOKE);
        assertThrows(ServiceResolutionException.class, () -> legacy.resolve(Runnable.class, null));
        assertSame(legacy.resolve(Dependency.class, ""), legacy.resolve(Dependency.class, null));
    }

    static class Owner implements Service {
        @Register(identifier = "owned")
        String value = "value";
    }

    static class Persistent implements PersistentService {
        @Register
        Long value = 3L;
    }

    @Test
    void ownerUnregisterDoesNotRemoveOthers() {
        var legacy = new Implements();
        var first = new Owner();
        var second = new Owner();
        var persistent = new Persistent();
        legacy.registerClass(first);
        legacy.registerClass(second);
        legacy.registerClass(persistent);
        legacy.update(Integer.class, 1);
        legacy.unregisterAll(first);
        assertEquals("value", legacy.fetchClass(String.class, "owned", EmptyImplementAction.NULL));
        legacy.unregisterAll(second);
        legacy.unregisterAll(persistent);
        assertFalse(legacy.isImplementedClass(String.class, "owned"));
        assertEquals(3L, legacy.fetchClass(Long.class));
        assertEquals(1, legacy.fetchClass(Integer.class));
        assertThrows(
            UnsupportedOperationException.class,
            () -> legacy.getRegistrationMap().clear()
        );
    }

    static class A {
        A(@Implement B b) {}
    }

    static class B {
        B(@Implement A a) {}
    }

    @Test
    void reflectiveCircularDependencyFails() {
        var legacy = new Implements();
        assertTrue(
            assertThrows(ServiceResolutionException.class, () -> legacy.resolve(A.class, null))
                .getMessage()
                .contains("Circular")
        );
        assertFalse(legacy.isImplementedClass(A.class));
        assertFalse(legacy.isImplementedClass(B.class));
    }

    static class Singleton {
        static final AtomicInteger calls = new AtomicInteger();

        Singleton() {
            calls.incrementAndGet();
        }
    }

    @Test
    void globalFetchConcurrent() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<Singleton>>();
            for (int i = 0; i < 100; i++) {
                tasks.add(executor.submit(() -> Implements.fetch(Singleton.class)));
            }
            var first = tasks.getFirst().get(5, TimeUnit.SECONDS);
            for (var task : tasks) {
                assertSame(first, task.get(5, TimeUnit.SECONDS));
            }
            assertEquals(1, Singleton.calls.get());
        } finally {
            Implements.unregister(RegistrationData.fromData(Singleton.class));
        }
    }

    interface Component {}

    static class Alpha implements Component {}

    static class Beta implements Component {}

    @Test
    void explicitComponentArrayWorksWithDifferentImplementations() {
        Component[] values = Implements.createInstances(Component.class, Alpha.class, Beta.class);
        assertInstanceOf(Alpha.class, values[0]);
        assertInstanceOf(Beta.class, values[1]);
        try {
            Set<Component> set = Implements.registerImpls(Component.class, Alpha.class, Beta.class).asSet();
            assertEquals(2, set.size());
            assertSame(set, Implements.fetch(Set.class));
        } finally {
            Implements.unregister(RegistrationData.fromData(Set.class));
        }
    }
}
