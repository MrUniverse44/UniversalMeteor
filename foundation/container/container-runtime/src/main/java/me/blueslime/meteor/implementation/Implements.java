package me.blueslime.meteor.implementation;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.container.runtime.InjectionEngine;
import me.blueslime.meteor.container.runtime.ServiceContainer;
import me.blueslime.meteor.implementation.abstracts.AbstractImplementer;
import me.blueslime.meteor.implementation.data.EmptyImplementAction;
import me.blueslime.meteor.implementation.factory.ImplementFactory;
import me.blueslime.meteor.implementation.registration.*;
import me.blueslime.meteor.implementation.service.Service;

import java.lang.reflect.Array;
import java.util.*;

/** Compatibility facade for the v3 API. New applications may use a scoped ServiceContainer. */
@SuppressWarnings("unused")
public class Implements extends AbstractImplementer {
    private final ServiceContainer container = new ServiceContainer();

    public ServiceContainer container() {
        return container;
    }

    public static ServiceContainer globalContainer() {
        return inst().container;
    }

    /** A read-only snapshot. Use update/unregister for mutation. */
    public Map<RegistrationData, Object> getRegistrationMap() {
        var result = new HashMap<RegistrationData, Object>();
        container
            .snapshot()
            .forEach(
                (key, binding) -> {
                    Object owner = binding.options().owner();
                    Service service = owner instanceof Service s
                        ? s
                        : binding.options().persistent()
                            ? RegisteredServiceInstance.getInstance()
                            : null;
                    result.put(
                        RegistrationData.fromData(
                            service,
                            key.type(),
                            key.identifier()
                        ),
                        binding.value()
                    );
                }
            );
        return Map.copyOf(result);
    }

    public void unregisterAll(RegistrationData... all) {
        for (var data : all) {
            container.unregister(key(data));
        }
    }

    public void unregisterAll(Service service) {
        Objects.requireNonNull(service, "service");
        if (!service.isPersistent()) {
            container.unregisterOwner(service);
        }
    }

    public <T> T create(Class<T> clazz) {
        T instance = InjectionEngine.construct(clazz, legacyResolver);
        registerClass(instance);
        return instance;
    }

    public void registerAll(Object... classes) {
        for (Object instance : classes) {
            registerClass(instance);
        }
    }

    public void registerClass(Object instancedClass) {
        Objects.requireNonNull(instancedClass, "instance");
        InjectionEngine.inject(instancedClass, legacyResolver);
        var options = instancedClass instanceof Service s
            ? new RegistrationOptions(s, s.isPersistent())
            : RegistrationOptions.DEFAULT;
        container.replaceAll(InjectionEngine.exports(instancedClass, options));
    }

    private final ServiceResolver legacyResolver = new ServiceResolver() {
        @Override
        public <T> Optional<T> find(ServiceKey<T> key) {
            return container.find(key);
        }

        @Override
        public <T> T require(ServiceKey<T> key) {
            return resolve(key.type(), key.identifier());
        }
    };

    /** Hot path: one exact lookup. The missing-service policy is read only on a miss. */
    public <T> T resolve(Class<T> type, String id) {
        T existing = container.fetch(type, id);
        if (existing != null) {
            return existing;
        }
        return fetchClass(RegistrationData.fromData(type, id), getMode());
    }

    private EmptyImplementAction getMode() {
        return container.getOrCreate(
            ServiceKey.of(EmptyImplementAction.class),
            ignored -> EmptyImplementAction.INVOKE
        );
    }

    @SuppressWarnings("unchecked")
    private static <T> ServiceKey<T> key(RegistrationData data) {
        return ServiceKey.of((Class<T>) data.getInstance(), data.getIdentifier());
    }

    private static RegistrationOptions options(RegistrationData data) {
        Service owner = data.getParentService();
        return new RegistrationOptions(owner, owner != null && owner.isPersistent());
    }

    public <T> T fetchClass(RegistrationData data) {
        ServiceKey<T> key = key(data);
        if (key.type() == EmptyImplementAction.class && !key.named()) {
            return key.cast(getMode());
        }
        return container.fetch(key.type(), key.identifier());
    }

    public <T> T fetchClass(RegistrationData data, EmptyImplementAction implement) {
        ServiceKey<T> key = key(data);
        T existing = fetchClass(data);
        if (existing != null || implement != EmptyImplementAction.INVOKE) {
            return existing;
        }
        return container.getOrCreate(key, ignored -> create(key.type()), options(data));
    }

    public boolean isImplemented(RegistrationData data) {
        return container.find(key(data)).isPresent();
    }

    public <T> T fetchClass(Class<T> clazz) {
        return fetchClass(RegistrationData.fromData(clazz));
    }

    public <T> T fetchClass(Class<T> clazz, EmptyImplementAction implement) {
        return fetchClass(RegistrationData.fromData(clazz), implement);
    }

    public <T> T fetchClass(Class<T> clazz, String identifier, EmptyImplementAction implement) {
        return fetchClass(RegistrationData.fromData(clazz, identifier), implement);
    }

    public <T> boolean isImplementedClass(Class<T> clazz) {
        return isImplemented(RegistrationData.fromData(clazz));
    }

    public <T> boolean isImplementedClass(Class<T> clazz, String identifier) {
        return isImplemented(RegistrationData.fromData(clazz, identifier));
    }

    public <T> T update(RegistrationData data, T newValue) {
        ServiceKey<T> key = key(data);
        return container.replace(key, newValue, options(data)).orElse(null);
    }

    public <T> T update(Class<T> clazz, T newValue) {
        return update(RegistrationData.fromData(clazz), newValue);
    }

    public <T> T update(Class<T> clazz, String identifier, T newValue) {
        return update(RegistrationData.fromData(clazz, identifier), newValue);
    }

    public <T> T update(Class<T> clazz, T newValue, boolean persist) {
        return update(clazz, null, newValue, persist);
    }

    public <T> T update(Class<T> clazz, String identifier, T newValue, boolean persist) {
        return update(
            RegistrationData.fromData(
                persist ? RegisteredServiceInstance.getInstance() : null,
                clazz,
                identifier
            ),
            newValue
        );
    }

    public static void addRegistrationData(RegistrationData data, Object value) {
        inst().update(data, value);
    }

    @SafeVarargs
    public static <T, V extends T> ImplementFactory<T, V> registerImpls(
        Class<T> type,
        V... values
    ) {
        return new ImplementFactory<>(values);
    }

    @SafeVarargs
    @SuppressWarnings("unchecked")
    public static <T, V extends T> ImplementFactory<T, V> registerImpls(
        Class<T> type,
        Class<? extends V>... values
    ) {
        return new ImplementFactory<>((V[]) createInstances(type, values));
    }

    /**
     * Legacy overload. The most specific common superclass is used for heterogeneous classes.
     * Prefer the overload with an explicit component type, especially for interface arrays.
     */
    @SuppressWarnings("unchecked")
    public static <T> T[] createInstances(Class<T>[] values) {
        Class<?> component = values.length == 0 ? Object.class : values[0];
        for (Class<?> value : values) {
            while (!component.isAssignableFrom(value)) {
                component = component.getSuperclass();
                if (component == null) {
                    component = Object.class;
                    break;
                }
            }
        }
        return createInstances((Class<T>) component, values);
    }

    @SafeVarargs
    @SuppressWarnings("unchecked")
    public static <T> T[] createInstances(Class<T> component, Class<? extends T>... types) {
        T[] instances = (T[]) Array.newInstance(component, types.length);
        for (int i = 0; i < types.length; i++) {
            instances[i] = createInstance(types[i]);
        }
        return instances;
    }
}
