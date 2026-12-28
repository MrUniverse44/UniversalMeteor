package me.blueslime.meteor.commands.api;

import java.util.List;

public record CommandRoutes(
    long revision,
    List<CommandRoute> routes
) {
    public CommandRoutes {
        if (revision < 0) {
            throw new IllegalArgumentException("Negative revision");
        }
        routes = List.copyOf(routes);
    }
}
