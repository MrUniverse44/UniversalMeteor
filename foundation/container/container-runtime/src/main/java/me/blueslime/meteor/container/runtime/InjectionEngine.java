package me.blueslime.meteor.container.runtime;

import me.blueslime.meteor.container.api.*;
import me.blueslime.meteor.implementation.data.Implement;
import me.blueslime.meteor.implementation.data.Register;

import java.lang.reflect.*;
import java.util.*;

/** Generated phase dispatch with cached reflection fallback, scoped to the actual loaded Class. */
public final class InjectionEngine {
    private InjectionEngine() {}

    private record ConstructorPlan(
        Constructor<?> constructor,
        List<ServiceKey<?>> parameters
    ) {}

    private record FieldPlan(
        Field field,
        ServiceKey<?> key
    ) {}

    private record MethodPlan(
        Method method,
        List<ServiceKey<?>> parameters
    ) {}

    private record ProviderPlan(
        Method method,
        ServiceKey<?> key
    ) {}

    private record Members(
        List<FieldPlan> injections,
        List<MethodPlan> methods,
        List<FieldPlan> fields,
        List<ProviderPlan> providers
    ) {}

    private static final ClassValue<ConstructorPlan> CONSTRUCTORS = new ClassValue<>() {
        @Override
        protected ConstructorPlan computeValue(Class<?> type) {
            if (type.isInterface()
                || Modifier.isAbstract(type.getModifiers())
                || type.isEnum()
                || type.isArray()
                || type.isPrimitive()) {
                throw failure(
                    "Cannot instantiate "
                        + type.getTypeName()
                        + "; register a concrete instance or factory"
                );
            }
            List<Constructor<?>> constructors = List.of(type.getDeclaredConstructors());
            var explicit = constructors.stream()
                .filter(c -> c.isAnnotationPresent(Implement.class))
                .toList();
            if (explicit.size() > 1) {
                throw failure("Multiple @Implement constructors in " + type.getName());
            }
            Constructor<?> selected;
            if (!explicit.isEmpty()) {
                selected = explicit.getFirst();
            } else {
                var annotated = constructors.stream()
                    .filter(
                        c -> c.getParameterCount() > 0
                            && Arrays.stream(c.getParameters())
                                .allMatch(
                                    p -> p
                                        .isAnnotationPresent(
                                            Implement.class
                                        )
                                )
                    )
                    .toList();
                if (annotated.size() > 1) {
                    throw failure("Ambiguous injectable constructors in " + type.getName());
                }
                selected = annotated.isEmpty()
                    ? constructors.stream()
                        .filter(c -> c.getParameterCount() == 0)
                        .findFirst()
                        .orElseThrow(
                            () -> failure(
                                "No injectable constructor in "
                                    + type.getName()
                            )
                        )
                    : annotated.getFirst();
            }
            accessible(selected);
            return new ConstructorPlan(
                selected,
                parameters(selected, selected.getAnnotation(Implement.class))
            );
        }
    };

    private static final ClassValue<Members> MEMBERS = new ClassValue<>() {
        @Override
        protected Members computeValue(Class<?> type) {
            var hierarchy = new ArrayList<Class<?>>();
            for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
                hierarchy.add(c);
            }
            Collections.reverse(hierarchy);
            var injections = new ArrayList<FieldPlan>();
            var methods = new ArrayList<MethodPlan>();
            var fields = new ArrayList<FieldPlan>();
            var providers = new ArrayList<ProviderPlan>();
            var exports = new HashSet<ServiceKey<?>>();
            for (Class<?> c : hierarchy) {
                Field[] declaredFields = c.getDeclaredFields();
                Arrays.sort(declaredFields, Comparator.comparing(Field::getName));
                for (Field field : declaredFields) {
                    Implement inject = field.getAnnotation(Implement.class);
                    Register register = field.getAnnotation(Register.class);
                    if (inject != null) {
                        if (Modifier.isStatic(field.getModifiers())
                            || Modifier.isFinal(field.getModifiers())) {
                            throw failure(
                                "@Implement requires a non-static, non-final field: "
                                    + field
                            );
                        }
                        accessible(field);
                        injections.add(
                            new FieldPlan(
                                field,
                                ServiceKey.of(
                                    field.getType(),
                                    inject.identifier()
                                )
                            )
                        );
                    }
                    if (register != null) {
                        accessible(field);
                        var key = ServiceKey.of(field.getType(), register.identifier());
                        unique(exports, key);
                        fields.add(new FieldPlan(field, key));
                    }
                }
                Method[] declaredMethods = c.getDeclaredMethods();
                Arrays.sort(declaredMethods, Comparator.comparing(Method::toGenericString));
                for (Method method : declaredMethods) {
                    if (method.isBridge()
                        || method.isSynthetic()
                        || overridden(method, hierarchy)) {
                        continue;
                    }
                    Implement inject = method.getAnnotation(Implement.class);
                    Register register = method.getAnnotation(Register.class);
                    if (inject != null) {
                        if (Modifier.isStatic(method.getModifiers())
                            || method.getReturnType() != void.class) {
                            throw failure(
                                "@Implement method must be an instance void method: "
                                    + method
                            );
                        }
                        accessible(method);
                        methods.add(new MethodPlan(method, parameters(method, inject)));
                    }
                    if (register != null) {
                        if (method.getReturnType() == void.class
                            || method.getParameterCount() != 0) {
                            throw failure(
                                "@Register requires a no-argument, non-void method: "
                                    + method
                            );
                        }
                        accessible(method);
                        var key = ServiceKey.of(
                            method.getReturnType(),
                            register.identifier()
                        );
                        unique(exports, key);
                        providers.add(new ProviderPlan(method, key));
                    }
                }
            }
            return new Members(
                List.copyOf(injections),
                List.copyOf(methods),
                List.copyOf(fields),
                List.copyOf(providers)
            );
        }
    };

    private static boolean overridden(Method method, List<Class<?>> hierarchy) {
        int modifiers = method.getModifiers();
        if (Modifier.isPrivate(modifiers)
            || Modifier.isStatic(modifiers)
            || Modifier.isFinal(modifiers)) {
            return false;
        }
        for (Class<?> c : hierarchy) {
            if (c == method.getDeclaringClass()
                || !method.getDeclaringClass().isAssignableFrom(c)) {
                continue;
            }
            try {
                var child = c.getDeclaredMethod(method.getName(), method.getParameterTypes());
                if (Modifier.isStatic(child.getModifiers())
                    || Modifier.isPrivate(child.getModifiers())) {
                    continue;
                }
                if (Modifier.isPublic(modifiers)
                    || Modifier.isProtected(modifiers)
                    || c.getPackageName().equals(method.getDeclaringClass().getPackageName())) {
                    return true;
                }
            } catch (NoSuchMethodException ignored) {
                // No matching declaration in this subclass.
            }
        }
        return false;
    }

    private static List<ServiceKey<?>> parameters(Executable executable, Implement annotation) {
        String defaultId = annotation == null ? "" : annotation.identifier();
        if (!defaultId.isEmpty() && executable.getParameterCount() != 1) {
            throw failure(
                "A constructor/method identifier requires exactly one parameter: "
                    + executable
            );
        }
        var keys = new ArrayList<ServiceKey<?>>();
        for (Parameter parameter : executable.getParameters()) {
            Implement p = parameter.getAnnotation(Implement.class);
            keys.add(ServiceKey.of(parameter.getType(), p == null ? defaultId : p.identifier()));
        }
        return List.copyOf(keys);
    }

    private static void unique(Set<ServiceKey<?>> keys, ServiceKey<?> key) {
        if (!keys.add(key)) {
            throw failure("Duplicate @Register binding: " + key);
        }
    }

    private static void accessible(AccessibleObject member) {
        if (!member.trySetAccessible()) {
            throw failure(
                "Cannot access " + member + "; open the declaring package or use a factory"
            );
        }
    }

    private static Object[] arguments(List<ServiceKey<?>> keys, ServiceResolver resolver) {
        Object[] values = new Object[keys.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = resolver.require(keys.get(i));
        }
        return values;
    }

    public static <T> T construct(Class<T> type, ServiceResolver resolver) {
        var compiled = CompiledPlans.find(type);
        if (compiled.isPresent() && compiled.get().supports(CompiledServicePlan.Phase.CONSTRUCT)) {
            return compiled.get().construct(resolver);
        }
        var plan = CONSTRUCTORS.get(type);
        try {
            return type.cast(
                plan.constructor().newInstance(arguments(plan.parameters(), resolver))
            );
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw reflectionFailure("Cannot construct " + type.getName(), e);
        }
    }

    public static void inject(Object instance, ServiceResolver resolver) {
        injectTyped(instance, resolver);
    }

    @SuppressWarnings("unchecked")
    private static <T> void injectTyped(T instance, ServiceResolver resolver) {
        var compiled = CompiledPlans.find((Class<T>) instance.getClass());
        if (compiled.isPresent() && compiled.get().supports(CompiledServicePlan.Phase.INJECT)) {
            compiled.get().inject(instance, resolver);
            return;
        }
        var plan = MEMBERS.get(instance.getClass());
        try {
            for (var field : plan.injections()) {
                field.field().set(instance, resolver.require(field.key()));
            }
            for (var method : plan.methods()) {
                method.method().invoke(instance, arguments(method.parameters(), resolver));
            }
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw reflectionFailure("Cannot inject " + instance.getClass().getName(), e);
        }
    }

    public static List<ServiceBinding<?>> exports(Object instance, RegistrationOptions options) {
        return exportsTyped(instance, options);
    }

    @SuppressWarnings("unchecked")
    private static <T> List<ServiceBinding<?>> exportsTyped(
        T instance,
        RegistrationOptions options
    ) {
        var compiled = CompiledPlans.find((Class<T>) instance.getClass());
        if (compiled.isPresent() && compiled.get().supports(CompiledServicePlan.Phase.EXPORT)) {
            return compiled.get().exports(instance, options);
        }
        var plan = MEMBERS.get(instance.getClass());
        var bindings = new ArrayList<ServiceBinding<?>>();
        try {
            for (var field : plan.fields()) {
                Object value = field.field().get(instance);
                if (value != null) {
                    bindings.add(binding(field.key(), value, options));
                }
            }
            for (var provider : plan.providers()) {
                Object value = provider.method().invoke(instance);
                if (value == null) {
                    throw failure("@Register returned null: " + provider.method());
                }
                bindings.add(binding(provider.key(), value, options));
            }
        } catch (ReflectiveOperationException | IllegalArgumentException e) {
            throw reflectionFailure(
                "Cannot export bindings from " + instance.getClass().getName(),
                e
            );
        }
        return List.copyOf(bindings);
    }

    private static <T> ServiceBinding<T> binding(
        ServiceKey<T> key,
        Object value,
        RegistrationOptions options
    ) {
        return new ServiceBinding<>(key, key.cast(value), options);
    }

    private static ServiceResolutionException failure(String message) {
        return new ServiceResolutionException(message);
    }

    private static ServiceResolutionException reflectionFailure(
        String message,
        Exception exception
    ) {
        Throwable cause = exception instanceof InvocationTargetException invocation
            ? invocation.getCause()
            : exception;
        if (cause instanceof Error error) {
            throw error;
        }
        return new ServiceResolutionException(message + ": " + cause, cause);
    }
}
