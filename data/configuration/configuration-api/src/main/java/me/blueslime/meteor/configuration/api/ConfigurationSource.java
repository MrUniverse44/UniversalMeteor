package me.blueslime.meteor.configuration.api;

import me.blueslime.meteor.serialization.api.DataValue;
import java.io.IOException;
import java.util.Optional;

/**
 * Storage boundary. Empty means missing only, never invalid or unreadable. Implementations must
 * publish all-or-nothing writes and create must not replace an existing value.
 */
public interface ConfigurationSource {
    Optional<DataValue.ObjectValue> read() throws IOException;

    boolean create(DataValue.ObjectValue document) throws IOException;

    void replace(DataValue.ObjectValue document) throws IOException;
}
