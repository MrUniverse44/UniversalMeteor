package me.blueslime.meteor.commands.api;

import me.blueslime.meteor.core.api.NamespacedKey;
import java.util.Set;

/**
 * Withdraw just this atomic registration batch. Already admitted calls may finish. Close the owner
 * to retire them.
 */
public interface CommandRegistration extends AutoCloseable {
    Set<NamespacedKey> ids();

    boolean isActive();

    @Override
    void close();
}
