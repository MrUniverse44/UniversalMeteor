package me.blueslime.meteor.serialization.api;

import java.util.Objects;
import java.util.function.Function;

/** Explicit conversion, independent of JSON/YAML, reflection, registries or storage drivers. */
public interface Codec<T> {
    DataValue encode(T value);

    T decode(DataValue value);

    static <T> Codec<T> of(Function<T, DataValue> encoder, Function<DataValue, T> decoder) {
        Objects.requireNonNull(encoder);
        Objects.requireNonNull(decoder);
        return new Codec<>() {
            @Override
            public DataValue encode(T value) {
                return Objects.requireNonNull(
                    encoder.apply(Objects.requireNonNull(value)),
                    "encoded value"
                );
            }

            @Override
            public T decode(DataValue value) {
                return Objects.requireNonNull(
                    decoder.apply(Objects.requireNonNull(value)),
                    "decoded value"
                );
            }
        };
    }

    default <U> Codec<U> xmap(Function<T, U> read, Function<U, T> write) {
        Objects.requireNonNull(read);
        Objects.requireNonNull(write);
        return of(value -> encode(write.apply(value)), value -> read.apply(decode(value)));
    }
}
