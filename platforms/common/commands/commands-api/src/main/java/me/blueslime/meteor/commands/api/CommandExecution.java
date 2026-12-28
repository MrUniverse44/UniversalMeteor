package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.platforms.api.scheduler.ExecutionTarget;
import java.util.Objects;

/** CALLER is an explicit adapter contract. No automatic global/main-thread fallback. */
public sealed interface CommandExecution
    permits CommandExecution.Caller,
    CommandExecution.Source,
    CommandExecution.Target,
    CommandExecution.Dynamic {
    record Caller() implements CommandExecution {}

    record Source() implements CommandExecution {}

    record Target(
        ExecutionTarget target
    ) implements CommandExecution {
        public Target {
            Objects.requireNonNull(target);
        }
    }

    @FunctionalInterface
    interface Resolver {
        ExecutionTarget resolve(CommandContext context) throws Exception;
    }

    record Dynamic(
        Resolver resolver
    ) implements CommandExecution {
        public Dynamic {
            Objects.requireNonNull(resolver);
        }
    }

    static Caller caller() {
        return new Caller();
    }

    static Source source() {
        return new Source();
    }

    static Target target(ExecutionTarget target) {
        return new Target(target);
    }

    static Target async() {
        return target(ExecutionTarget.async());
    }

    static Dynamic dynamic(Resolver resolver) {
        return new Dynamic(resolver);
    }
}
