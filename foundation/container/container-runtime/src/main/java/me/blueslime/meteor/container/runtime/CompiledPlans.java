package me.blueslime.meteor.container.runtime;

import me.blueslime.meteor.container.api.CompiledServicePlan;
import me.blueslime.meteor.container.api.ServiceResolutionException;
import java.lang.reflect.InvocationTargetException;
import java.util.*;

/**
 * One exact companion lookup per loaded Class. The opt-in javac nestmate is preferred only when it
 * identifies the exact declaring Class and supports every phase. Otherwise the existing APT
 * companion or cached reflection remains authoritative. ClassValue ownership follows the defining
 * class. No classpath scan, TCCL or compiler dependency.
 */
public final class CompiledPlans {
    private CompiledPlans() {}

    private static final ClassValue<Optional<CompiledServicePlan<?>>> PLANS = new ClassValue<>() {
        @Override
        protected Optional<CompiledServicePlan<?>> computeValue(Class<?> type) {
            var nested = load(type, type.getName() + "$" + CompiledServicePlan.SUFFIX, true);
            if (nested.isPresent()) {
                return nested;
            }
            return load(type, type.getName() + CompiledServicePlan.SUFFIX, false);
        }
    };

    private static Optional<CompiledServicePlan<?>> load(
        Class<?> type,
        String name,
        boolean nested
    ) {
        try {
            Class<?> companion = Class.forName(name, false, type.getClassLoader());
            // Parent delegation must never substitute a companion for a different generation.
            if (companion.getClassLoader() != type.getClassLoader()) {
                return Optional.empty();
            }
            if (nested && companion.getDeclaringClass() != type) {
                return Optional.empty();
            }
            if (!CompiledServicePlan.class.isAssignableFrom(companion)) {
                if (nested) {
                    return Optional.empty();
                } // a user-owned nested name is not a plan
                throw new ServiceResolutionException("Invalid generated service plan: " + name);
            }
            var plan = (CompiledServicePlan<?>) companion.getConstructor().newInstance();
            if (plan.type() != type) {
                throw new ServiceResolutionException(
                    "Generated service plan type mismatch: " + name
                );
            }
            if (nested
                && !Arrays.stream(CompiledServicePlan.Phase.values())
                    .allMatch(plan::supports)) {
                return Optional.empty();
            }
            return Optional.of(plan);
        } catch (ClassNotFoundException absent) {
            return Optional.empty();
        } catch (InvocationTargetException ex) {
            if (ex.getCause() instanceof Error error) {
                throw error;
            }
            throw new ServiceResolutionException(
                "Cannot initialize generated service plan: " + name,
                ex.getCause()
            );
        } catch (ReflectiveOperationException | LinkageError ex) {
            throw new ServiceResolutionException(
                "Cannot load generated service plan: " + name + "; rebuild the module",
                ex
            );
        }
    }

    @SuppressWarnings("unchecked")
    public static <T> Optional<CompiledServicePlan<T>> find(Class<T> type) {
        return (Optional<CompiledServicePlan<T>>) (Optional<?>) PLANS.get(type);
    }
}
