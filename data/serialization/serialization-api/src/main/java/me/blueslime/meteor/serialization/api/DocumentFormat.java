package me.blueslime.meteor.serialization.api;

/** Syntax adapter. Implementations are reusable and thread-safe. */
public interface DocumentFormat {
    String name();

    SerializationLimits limits();

    DataValue decode(String text);

    String encode(DataValue value);

    default DataValue.ObjectValue decodeObject(String text) {
        if (decode(text) instanceof DataValue.ObjectValue object) {
            return object;
        }
        throw new SerializationException("Expected an object at document root");
    }
}
