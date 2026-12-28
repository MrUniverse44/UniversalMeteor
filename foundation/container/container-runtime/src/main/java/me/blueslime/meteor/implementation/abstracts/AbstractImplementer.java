package me.blueslime.meteor.implementation.abstracts;

import me.blueslime.meteor.implementation.Implements;
import me.blueslime.meteor.implementation.registration.RegistrationData;
import me.blueslime.meteor.implementation.service.Service;

public abstract class AbstractImplementer {
    private static final class Holder {
        private static final Implements INSTANCE = new Implements();
    }

    protected static Implements inst() {
        return Holder.INSTANCE;
    }

    // Public Static Methods for Registering, Unregistering and Fetching Classes
    public static void register(Object... classes) {
        inst().registerAll(classes);
    }

    public static void unregister(RegistrationData... all) {
        inst().unregisterAll(all);
    }

    public static void unregister(Service service) {
        inst().unregisterAll(service);
    }

    public static <T> T fetch(Class<T> clazz) {
        return inst().resolve(clazz, null);
    }

    public static <T> T fetch(Class<T> clazz, String identifier) {
        return inst().resolve(clazz, identifier);
    }

    public static <T> boolean isImplemented(Class<T> clazz) {
        return inst().isImplementedClass(clazz);
    }

    public static <T> boolean isImplemented(Class<T> clazz, String identifier) {
        return inst().isImplementedClass(clazz, identifier);
    }

    public static <T> T setEntry(Class<T> clazz, T newValue) {
        return inst().update(clazz, newValue);
    }

    public static <T> T setEntry(Class<T> clazz, String identifier, T newValue) {
        return inst().update(clazz, identifier, newValue);
    }

    public static <T> T setEntry(Class<T> clazz, T newValue, boolean persist) {
        return inst().update(clazz, newValue, persist);
    }

    public static <T> T setEntry(Class<T> clazz, String identifier, T newValue, boolean persist) {
        return inst().update(clazz, identifier, newValue, persist);
    }

    public static <T> T setEntry(Class<T> clazz) {
        return inst().update(clazz, createInstance(clazz));
    }

    public static <T> T setEntry(Class<T> clazz, String identifier) {
        return inst().update(clazz, identifier, createInstance(clazz));
    }

    public static <T> T setEntry(Class<T> clazz, boolean persist) {
        return inst().update(clazz, createInstance(clazz), persist);
    }

    public static <T> T setEntry(Class<T> clazz, String identifier, boolean persist) {
        return inst().update(clazz, identifier, createInstance(clazz), persist);
    }

    /**
     * Creates an instance of a given class.
     *
     * @param clazz the class to create an instance of.
     * @return the created instance.
     */
    public static <T> T createInstance(Class<T> clazz) {
        return inst().create(clazz);
    }
}
