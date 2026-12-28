package me.blueslime.meteor.configuration.api;

import java.util.Objects;
import java.util.function.Function;

/** Compile validated keys to a typed immutable model (e.g. record or compiled templates). */
public record ConfigurationDefinition<T>(
    ConfigurationSchema schema,
    Function<ConfigValues, T> compiler
) {
    public ConfigurationDefinition {
        Objects.requireNonNull(schema);
        Objects.requireNonNull(compiler);
    }

    public static ConfigurationDefinition<ConfigValues> values(ConfigurationSchema schema) {
        return new ConfigurationDefinition<>(schema, values -> values);
    }

    public T compile(ConfigValues values) {
        return Objects.requireNonNull(compiler.apply(values), "compiled configuration");
    }
}
