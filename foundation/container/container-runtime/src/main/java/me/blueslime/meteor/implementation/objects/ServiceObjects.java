package me.blueslime.meteor.implementation.objects;

import me.blueslime.meteor.implementation.Implementer;
import me.blueslime.meteor.implementation.Implements;
import me.blueslime.meteor.implementation.service.Service;

import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import java.util.function.Consumer;

@SuppressWarnings("unused")
public class ServiceObjects<T extends Service> implements Implementer {

    private final Set<Exception> exceptionSet = new HashSet<>();
    private final Set<T> serviceSet = new HashSet<>();

    public ServiceObjects() {}

    @SafeVarargs
    public final ServiceObjects<T> at(T... service) {
        Collections.addAll(serviceSet, service);
        return this;
    }

    @SafeVarargs
    public final ServiceObjects<T> at(Class<? extends T>... service) {
        for (Class<? extends T> clazz : service) {
            try {
                serviceSet.add(Implements.createInstance(clazz));
            } catch (Exception e) {
                exceptionSet.add(e);
            }
        }
        return this;
    }

    public ServiceObjects<T> onThrow(Consumer<Exception> consumer) {
        for (Exception exception : exceptionSet) {
            consumer.accept(exception);
        }
        return this;
    }

    public ServiceObjects<T> execute(Consumer<T> execute) {
        for (T service : serviceSet) {
            try {
                execute.accept(service);
            } catch (Exception e) {
                exceptionSet.add(e);
            }
        }
        return this;
    }
}
