package me.blueslime.meteor.commands.api;

import java.util.List;
import java.util.Objects;

/** Parsing and completion run on the input caller. Use detached data and never block that lane. */
@FunctionalInterface
public interface ArgumentType<T> {
    T parse(String input) throws ArgumentParseException;

    default T parse(CommandSource source, ArgumentValues parsed, String input)
        throws ArgumentParseException {
        return parse(input);
    }

    default ArgumentSyntax syntax() {
        return ArgumentSyntax.string();
    }

    default List<String> suggest(CommandSource source, ArgumentValues parsed, String prefix) {
        return List.of();
    }

    default List<ArgumentSuggestion> suggestDetailed(
        CommandSource source,
        ArgumentValues parsed,
        String prefix
    ) {
        var candidates = Objects.requireNonNull(suggest(source, parsed, prefix));
        // Transform lazily: the runtime bounds scanning and does not allocate an unbounded copy.
        return new java.util.AbstractList<>() {
            public ArgumentSuggestion get(int index) {
                var value = candidates.get(index);
                return value == null ? null : ArgumentSuggestion.of(value);
            }

            public int size() {
                return candidates.size();
            }

            @Override
            public java.util.Iterator<ArgumentSuggestion> iterator() {
                var input = candidates.iterator();
                return new java.util.Iterator<>() {
                    public boolean hasNext() {
                        return input.hasNext();
                    }

                    public ArgumentSuggestion next() {
                        var value = input.next();
                        return value == null ? null : ArgumentSuggestion.of(value);
                    }
                };
            }
        };
    }
}
