package me.blueslime.meteor.container.api;

import java.util.List;

/**
 * Per-type source-generated companion. A phase is either wholly generated or delegated to the
 * runtime's cached reflective implementation. Never invoke both for a phase.
 */
public interface CompiledServicePlan<T> extends ServiceFactory<T> {
    String SUFFIX = "__MeteorServicePlan";

    enum Phase {
        CONSTRUCT,
        INJECT,
        EXPORT
    }

    Class<T> type();

    boolean supports(Phase phase);

    default T construct(ServiceResolver resolver) {
        throw new UnsupportedOperationException(
            "Construction requires runtime fallback: " + type().getName()
        );
    }

    default void inject(T instance, ServiceResolver resolver) {
        throw new UnsupportedOperationException(
            "Injection requires runtime fallback: " + type().getName()
        );
    }

    default List<ServiceBinding<?>> exports(T instance, RegistrationOptions options) {
        throw new UnsupportedOperationException(
            "Export requires runtime fallback: " + type().getName()
        );
    }

    /** Factory use does not publish exports. Use ServiceContainer.create for full registration. */
    @Override
    default T create(ServiceResolver resolver) {
        if (!supports(Phase.CONSTRUCT) || !supports(Phase.INJECT)) {
            throw new UnsupportedOperationException(
                "Use the container runtime for this partial plan: " + type().getName()
            );
        }
        T instance = construct(resolver);
        inject(instance, resolver);
        return instance;
    }
}
