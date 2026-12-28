package me.blueslime.meteor.serialization.api;

import java.util.Objects;

/** Bounds both decoding and encoding. Depth counts root as 1. Characters are UTF-16 units. */
public record SerializationLimits(
    int maxCharacters,
    int maxDepth,
    int maxNodes,
    int maxScalarCharacters
) {
    public static final SerializationLimits DEFAULT = new SerializationLimits(4_000_000, 64, 100_000, 262_144);

    public SerializationLimits {
        if (maxCharacters < 1
            || maxDepth < 1
            || maxDepth > 128
            || maxNodes < 1
            || maxScalarCharacters < 1
            || maxScalarCharacters > maxCharacters) {
            throw new IllegalArgumentException("Invalid serialization limits");
        }
    }

    public void checkText(String text) {
        if (Objects.requireNonNull(text).length() > maxCharacters) {
            throw new SerializationException("Document character limit exceeded");
        }
    }

    public void checkScalar(String text) {
        if (text.length() > maxScalarCharacters) {
            throw new SerializationException("Scalar character limit exceeded");
        }
    }

    /** BigDecimal parsing is bounded independently of large text scalars. */
    public void checkNumber(String text) {
        checkScalar(text);
        if (text.length() > 4096) {
            throw new SerializationException("Numeric token limit exceeded");
        }
    }

    /** Counts repeated nodes as repeated data, not only unique object identities. */
    public Budget budget() {
        return new Budget(this);
    }

    public void validate(DataValue value) {
        validate(Objects.requireNonNull(value), 1, budget());
    }

    private void validate(DataValue value, int depth, Budget budget) {
        budget.node(depth);
        switch (value) {
        case DataValue.ObjectValue object ->
            object.values()
                .forEach(
                    (key, child) -> {
                        checkScalar(key);
                        validate(child, depth + 1, budget);
                    }
                );
        case DataValue.ArrayValue array ->
            array.values().forEach(child -> validate(child, depth + 1, budget));
        case DataValue.StringValue string -> checkScalar(string.value());
        case DataValue.NumberValue number -> checkNumber(number.literal());
        case DataValue.BooleanValue ignored -> {
        }
        case DataValue.NullValue ignored -> {
        }
        }
    }

    public static final class Budget {
        private final SerializationLimits limits;
        private int nodes;

        private Budget(SerializationLimits limits) {
            this.limits = limits;
        }

        public void node(int depth) {
            if (depth < 1 || depth > limits.maxDepth) {
                throw new SerializationException("Document depth limit exceeded");
            }
            if (nodes == limits.maxNodes) {
                throw new SerializationException("Document node limit exceeded");
            }
            nodes++;
        }
    }
}
