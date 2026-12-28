package me.blueslime.meteor.commands.runtime.extensions;

import me.blueslime.meteor.commands.api.*;
import me.blueslime.meteor.extensions.api.ExtensionSession;
import java.util.Objects;
import java.util.concurrent.Callable;

/** Transfer command routes and callback lifetime to a reloadable extension generation. */
public final class ExtensionCommands {
    private ExtensionCommands() {}

    /** Call in activated(), not the staging/start hook. */
    public static CommandScope open(ExtensionSession session, CommandService service) {
        Objects.requireNonNull(session);
        Objects.requireNonNull(service);
        var activation = session.activation();
        var scope = service.openScope(
            activation.extension().child(activation.generation().toString()),
            new CommandCallbackGate() {
                @Override
                public <T> T invoke(Callable<T> work) throws Exception {
                    return session.invokeManaged(work);
                }
            }
        );
        try {
            return session.adoptScope(scope);
        } catch (RuntimeException ex) {
            try {
                scope.close();
            } catch (RuntimeException cleanup) {
                ex.addSuppressed(cleanup);
            }
            throw ex;
        }
    }
}
