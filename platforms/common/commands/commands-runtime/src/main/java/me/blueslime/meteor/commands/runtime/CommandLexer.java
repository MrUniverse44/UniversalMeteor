package me.blueslime.meteor.commands.runtime;

import java.util.*;

/**
 * Quoting and escaping are independent of platform or arguments. Whitespace outside quotes
 * separates tokens.
 */
final class CommandLexer {
    record Token(
        String text,
        int start,
        int end
    ) {}

    record Parsed(
        List<Token> complete,
        Token prefix
    ) {}

    static final class Syntax extends Exception {
        Syntax(String message) {
            super(message);
        }
    }

    static Parsed parse(String input, CommandLimits limits, boolean completion) throws Syntax {
        Objects.requireNonNull(input);
        if (input.length() > limits.maxInputChars()) {
            throw new Syntax("Command input is too long");
        }
        if (input.chars().anyMatch(c -> Character.isISOControl(c) && c != '\t')) {
            throw new Syntax("Invalid control character");
        }
        var words = new ArrayList<Token>();
        var value = new StringBuilder();
        int index = 0, start = -1;
        char quote = 0;
        boolean escaped = false;
        while (index < input.length() && Character.isWhitespace(input.charAt(index))) {
            index++;
        }
        if (index < input.length() && input.charAt(index) == '/') {
            index++;
        }
        for (; index < input.length(); index++) {
            char c = input.charAt(index);
            if (start < 0 && Character.isWhitespace(c)) {
                continue;
            }
            if (start < 0) {
                start = index;
            }
            if (escaped) {
                value.append(c);
                escaped = false;
                continue;
            }
            if (c == '\\') {
                escaped = true;
                continue;
            }
            if (quote != 0) {
                if (c == quote) {
                    quote = 0;
                } else {
                    value.append(c);
                }
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
                continue;
            }
            if (Character.isWhitespace(c)) {
                add(words, new Token(value.toString(), start, index), limits);
                value.setLength(0);
                start = -1;
                continue;
            }
            value.append(c);
        }
        if (completion) {
            var prefix = new Token(value.toString(), start < 0 ? input.length() : start, input.length());
            if (words.size() >= limits.maxTokens()) {
                throw new Syntax("Too many command tokens");
            }
            return new Parsed(List.copyOf(words), prefix);
        }
        if (escaped || quote != 0) {
            throw new Syntax("Unclosed quote or escape");
        }
        if (start >= 0) {
            add(words, new Token(value.toString(), start, input.length()), limits);
        }
        return new Parsed(List.copyOf(words), null);
    }

    private static void add(List<Token> words, Token token, CommandLimits limits) throws Syntax {
        if (words.size() >= limits.maxTokens()) {
            throw new Syntax("Too many command tokens");
        }
        words.add(token);
    }

    static String escape(String value) {
        if (!value.isEmpty()
            && value.chars()
                .noneMatch(
                    c -> Character.isWhitespace(c)
                        || c == '"'
                        || c == '\''
                        || c == '\\'
                )) {
            return value;
        }
        var escaped = new StringBuilder().append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '"' || c == '\\') {
                escaped.append('\\');
            }
            escaped.append(c);
        }
        return escaped.append('"').toString();
    }
}
