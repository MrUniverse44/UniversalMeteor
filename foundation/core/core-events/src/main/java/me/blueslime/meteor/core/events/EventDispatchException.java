package me.blueslime.meteor.core.events;

import me.blueslime.meteor.core.api.MeteorException;
import me.blueslime.meteor.core.api.NamespacedKey;

/** Optional throwing facade over DispatchReport. Does not mutate any listener's exception. */
public final class EventDispatchException extends MeteorException {
    private final DispatchReport report;

    public EventDispatchException(DispatchReport report) {
        super(
            NamespacedKey.of("meteor", "events/dispatch"),
            "Event dispatch: "
                + report.stopReason()
                + ", "
                + report.failures().size()
                + " listener failure(s)",
            report.failures().isEmpty() ? null : report.failures().getFirst().cause()
        );
        this.report = report;
        for (var failure : report.failures()) {
            if (failure.cause() != getCause()) {
                addSuppressed(failure.cause());
            }
            if (failure.handlerFailure() != null) {
                addSuppressed(failure.handlerFailure());
            }
        }
    }

    public DispatchReport report() {
        return report;
    }
}
