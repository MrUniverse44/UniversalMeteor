package me.blueslime.meteor.actions.api;

import me.blueslime.meteor.expressions.api.Expression;
import java.time.Duration;
import java.util.*;

/** Precompiled ordered program. Timed effects use a separate invocation-local absolute timeline. */
public record ActionPlan(
    List<Step> steps
) {
    public static final int MAX_STEPS = 4096;

    @FunctionalInterface
    public interface Delay {
        Duration resolve(ActionContext context);
    }

    public sealed interface Timing permits Immediate, At, After, Barrier {}

    public record Immediate() implements Timing {}

    /** Absolute monotonic offset. Await=true pauses the source program until this effect exits. */
    public record At(
        Delay delay,
        boolean await,
        boolean relative
    ) implements Timing {
        public At {
            Objects.requireNonNull(delay);
        }

        public At(Delay delay, boolean await) {
            this(delay, await, false);
        }

        public At(Delay delay) {
            this(delay, false, false);
        }
    }

    public record After(
        Delay delay
    ) implements Timing {
        public After {
            Objects.requireNonNull(delay);
        }
    }

    /** Wait for all earlier timed effects before continuing the source program. */
    public record Barrier() implements Timing {}

    public record Step(
        String type,
        ActionInstruction instruction,
        Optional<Expression> condition,
        Timing timing,
        boolean prepareAtScheduling
    ) {
        public Step {
            if (Objects.requireNonNull(type).isBlank()) {
                throw new IllegalArgumentException("type");
            }
            Objects.requireNonNull(instruction);
            Objects.requireNonNull(condition);
            Objects.requireNonNull(timing);
            if (condition.isPresent() && condition.get().type() != Expression.Type.BOOLEAN) {
                throw new IllegalArgumentException("Condition is not boolean");
            }
            if (prepareAtScheduling && (!(timing instanceof At) || condition.isPresent())) {
                throw new IllegalArgumentException(
                    "Prepared scheduling requires an unconditional absolute action"
                );
            }
            if (timing instanceof Barrier && condition.isPresent()) {
                throw new IllegalArgumentException("A barrier is unconditional");
            }
        }
    }

    public ActionPlan {
        steps = List.copyOf(steps);
        if (steps.size() > MAX_STEPS) {
            throw new IllegalArgumentException("Action limit");
        }
    }

    public static ActionPlan empty() {
        return new ActionPlan(List.of());
    }
}
