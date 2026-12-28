package me.blueslime.meteor.commands.api;

import java.util.*;

public final class ArgumentTypes {
    private ArgumentTypes() {}

    public static final ArgumentType<String> STRING = value -> value;
    public static final ArgumentType<UUID> UUID_TYPE = typed(
        ArgumentSyntax.word(),
        value -> {
            try {
                var id = UUID.fromString(value);
                if (!id.toString().equalsIgnoreCase(value)) {
                    throw new IllegalArgumentException();
                }
                return id;
            } catch (IllegalArgumentException ex) {
                throw new ArgumentParseException("Expected a UUID");
            }
        }
    );
    public static final ArgumentType<Boolean> BOOLEAN = new ArgumentType<>() {
        @Override
        public Boolean parse(String input) throws ArgumentParseException {
            return switch (input.toLowerCase(Locale.ROOT)) {
            case "true" -> true;
            case "false" -> false;
            default -> throw new ArgumentParseException("Expected true or false");
            };
        }

        @Override
        public ArgumentSyntax syntax() {
            return ArgumentSyntax.bool();
        }

        @Override
        public List<String> suggest(
            CommandSource source,
            ArgumentValues parsed,
            String prefix
        ) {
            return List.of("true", "false");
        }
    };

    public static ArgumentType<Integer> integer(int min, int max) {
        if (min > max) {
            throw new IllegalArgumentException("Invalid integer range");
        }
        return typed(
            new ArgumentSyntax.IntRange(min, max),
            value -> {
                try {
                    int n = Integer.parseInt(value);
                    if (n >= min && n <= max) {
                        return n;
                    }
                } catch (NumberFormatException ignored) {}
                throw new ArgumentParseException(
                    "Expected an integer from " + min + " to " + max
                );
            }
        );
    }

    public static ArgumentType<Long> longInteger(long min, long max) {
        if (min > max) {
            throw new IllegalArgumentException("Invalid long range");
        }
        return typed(
            new ArgumentSyntax.LongRange(min, max),
            value -> {
                try {
                    long n = Long.parseLong(value);
                    if (n >= min && n <= max) {
                        return n;
                    }
                } catch (NumberFormatException ignored) {}
                throw new ArgumentParseException(
                    "Expected an integer from " + min + " to " + max
                );
            }
        );
    }

    public static ArgumentType<Double> decimal(double min, double max) {
        if (!Double.isFinite(min) || !Double.isFinite(max) || min > max) {
            throw new IllegalArgumentException("Invalid decimal range");
        }
        return typed(
            new ArgumentSyntax.DoubleRange(min, max),
            value -> {
                try {
                    double n = Double.parseDouble(value);
                    if (Double.isFinite(n) && n >= min && n <= max) {
                        return n;
                    }
                } catch (NumberFormatException ignored) {}
                throw new ArgumentParseException(
                    "Expected a finite number from " + min + " to " + max
                );
            }
        );
    }

    public static ArgumentType<Float> floating(float min, float max) {
        return typed(
            new ArgumentSyntax.FloatRange(min, max),
            value -> {
                try {
                    float n = Float.parseFloat(value);
                    if (Float.isFinite(n) && n >= min && n <= max) {
                        return n;
                    }
                } catch (NumberFormatException ignored) {}
                throw new ArgumentParseException(
                    "Expected a finite float from " + min + " to " + max
                );
            }
        );
    }

    public static <T> ArgumentType<T> typed(ArgumentSyntax syntax, ArgumentType<T> delegate) {
        Objects.requireNonNull(syntax);
        Objects.requireNonNull(delegate);
        return new ArgumentType<>() {
            @Override
            public T parse(String value) throws ArgumentParseException {
                return delegate.parse(value);
            }

            @Override
            public T parse(CommandSource source, ArgumentValues parsed, String value)
                throws ArgumentParseException {
                return delegate.parse(source, parsed, value);
            }

            @Override
            public ArgumentSyntax syntax() {
                return syntax;
            }

            @Override
            public List<String> suggest(
                CommandSource source,
                ArgumentValues parsed,
                String prefix
            ) {
                return delegate.suggest(source, parsed, prefix);
            }

            @Override
            public List<ArgumentSuggestion> suggestDetailed(
                CommandSource source,
                ArgumentValues parsed,
                String prefix
            ) {
                return delegate.suggestDetailed(source, parsed, prefix);
            }
        };
    }

    public static <E extends Enum<E>> ArgumentType<E> enumeration(Class<E> type) {
        Objects.requireNonNull(type);
        var values = List.of(type.getEnumConstants());
        var labels = values.stream().map(e -> e.name().toLowerCase(Locale.ROOT)).toList();
        return new ArgumentType<>() {
            @Override
            public E parse(String value) throws ArgumentParseException {
                for (var item : values) {
                    if (item.name().equalsIgnoreCase(value)) {
                        return item;
                    }
                }
                throw new ArgumentParseException("Expected one of: " + String.join(", ", labels));
            }

            @Override
            public ArgumentSyntax syntax() {
                return ArgumentSyntax.word();
            }

            @Override
            public List<String> suggest(
                CommandSource source,
                ArgumentValues parsed,
                String prefix
            ) {
                return labels;
            }
        };
    }
}
