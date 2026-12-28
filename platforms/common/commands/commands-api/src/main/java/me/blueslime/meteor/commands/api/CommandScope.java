package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.core.api.QuiescentScope;
import java.util.List;

public interface CommandScope extends QuiescentScope {
    NamespacedKey owner();

    boolean isClosed();

    CommandRegistration registerAll(List<CommandDefinition> definitions);

    default CommandRegistration register(CommandDefinition definition) {
        return registerAll(List.of(definition));
    }
}
