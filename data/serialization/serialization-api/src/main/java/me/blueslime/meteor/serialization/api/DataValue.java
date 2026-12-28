package me.blueslime.meteor.serialization.api;

import java.math.BigDecimal;
import java.util.*;

/** Immutable format-neutral data. Missing keys are not the same as explicit nulls. */
public sealed interface DataValue
    permits DataValue.ObjectValue,
    DataValue.ArrayValue,
    DataValue.StringValue,
    DataValue.NumberValue,
    DataValue.BooleanValue,
    DataValue.NullValue {

    record ObjectValue(
        Map<String, DataValue> values
    ) implements DataValue {
        public ObjectValue {
            var copy = new LinkedHashMap<String, DataValue>();
            Objects.requireNonNull(values)
                .forEach(
                    (k, v) -> copy.put(validString(k), Objects.requireNonNull(v, "value"))
                );
            values = Collections.unmodifiableMap(copy);
        }

        public Optional<DataValue> get(String key) {
            return Optional.ofNullable(values.get(Objects.requireNonNull(key)));
        }

        public ObjectValue with(String key, DataValue value) {
            var copy = new LinkedHashMap<>(values);
            copy.put(validString(key), Objects.requireNonNull(value));
            return new ObjectValue(copy);
        }
    }

    record ArrayValue(
        List<DataValue> values
    ) implements DataValue {
        public ArrayValue {
            values = List.copyOf(values);
        }
    }

    record StringValue(
        String value
    ) implements DataValue {
        public StringValue {
            value = validString(value);
        }
    }

    /** Exact decimal values. Equivalent scales compare equal. No NaN or infinity. */
    record NumberValue(
        BigDecimal value
    ) implements DataValue {
        public NumberValue {
            Objects.requireNonNull(value);
            try {
                value = value.signum() == 0 ? BigDecimal.ZERO : value.stripTrailingZeros();
            } catch (ArithmeticException e) {
                throw new SerializationException("Number scale exceeds supported range", e);
            }
        }

        /** Plain integer for ordinary sizes. Exponent form for large magnitudes. */
        public String literal() {
            return value.scale() < 0 && (long) value.precision() - value.scale() <= 64
                ? value.toPlainString()
                : value.toString();
        }
    }

    record BooleanValue(
        boolean value
    ) implements DataValue {}

    enum NullValue implements DataValue {
        INSTANCE
    }

    static ObjectValue object(Map<String, DataValue> values) {
        return new ObjectValue(values);
    }

    static ObjectValue object() {
        return object(Map.of());
    }

    static ArrayValue array(List<DataValue> values) {
        return new ArrayValue(values);
    }

    static StringValue string(String value) {
        return new StringValue(value);
    }

    static NumberValue number(BigDecimal value) {
        return new NumberValue(value);
    }

    static NumberValue number(long value) {
        return number(BigDecimal.valueOf(value));
    }

    static BooleanValue bool(boolean value) {
        return new BooleanValue(value);
    }

    static NullValue nil() {
        return NullValue.INSTANCE;
    }

    private static String validString(String text) {
        Objects.requireNonNull(text, "string");
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (++i == text.length() || !Character.isLowSurrogate(text.charAt(i))) {
                    throw new SerializationException("Unpaired Unicode surrogate");
                }
            } else if (Character.isLowSurrogate(c)) {
                throw new SerializationException("Unpaired Unicode surrogate");
            }
        }
        return text;
    }
}
