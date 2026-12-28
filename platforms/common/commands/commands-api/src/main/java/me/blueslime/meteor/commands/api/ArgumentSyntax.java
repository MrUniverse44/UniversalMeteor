package me.blueslime.meteor.commands.api;

/** Detached, portable wire syntax. Native adapters use only vanilla argument codecs. */
public sealed interface ArgumentSyntax
    permits ArgumentSyntax.Word,
    ArgumentSyntax.StringValue,
    ArgumentSyntax.Bool,
    ArgumentSyntax.IntRange,
    ArgumentSyntax.LongRange,
    ArgumentSyntax.FloatRange,
    ArgumentSyntax.DoubleRange {
    record Word() implements ArgumentSyntax {}

    record StringValue() implements ArgumentSyntax {}

    record Bool() implements ArgumentSyntax {}

    record IntRange(
        int min,
        int max
    ) implements ArgumentSyntax {
        public IntRange {
            if (min > max) {
                throw new IllegalArgumentException("Invalid int bounds");
            }
        }
    }

    record LongRange(
        long min,
        long max
    ) implements ArgumentSyntax {
        public LongRange {
            if (min > max) {
                throw new IllegalArgumentException("Invalid long bounds");
            }
        }
    }

    record FloatRange(
        float min,
        float max
    ) implements ArgumentSyntax {
        public FloatRange {
            if (!Float.isFinite(min) || !Float.isFinite(max) || min > max) {
                throw new IllegalArgumentException("Invalid float bounds");
            }
        }
    }

    record DoubleRange(
        double min,
        double max
    ) implements ArgumentSyntax {
        public DoubleRange {
            if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
                throw new IllegalArgumentException("Invalid double bounds");
            }
        }
    }

    static ArgumentSyntax word() {
        return new Word();
    }

    static ArgumentSyntax string() {
        return new StringValue();
    }

    static ArgumentSyntax bool() {
        return new Bool();
    }
}
