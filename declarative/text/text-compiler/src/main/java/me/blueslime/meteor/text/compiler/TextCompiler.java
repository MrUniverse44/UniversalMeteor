package me.blueslime.meteor.text.compiler;

import me.blueslime.meteor.text.api.*;
import me.blueslime.meteor.text.api.Text.*;
import me.blueslime.meteor.text.legacy.LegacyText;
import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.Value;
import me.blueslime.meteor.expressions.compiler.ExpressionCompiler;
import me.blueslime.meteor.expressions.runtime.ExpressionRuntime;
import me.blueslime.meteor.placeholders.api.*;
import java.util.*;

/**
 * Precompile trusted formatting, typed expressions and placeholders. Interpolated values are
 * literal.
 */
public final class TextCompiler {
    public sealed interface Piece permits Literal, Placeholder, Computed {
        Style style();
    }

    public record Literal(
        String value,
        Style style
    ) implements Piece {}

    public record Placeholder(
        String id,
        Style style
    ) implements Piece {}

    public record Computed(
        Expression expression,
        Style style
    ) implements Piece {}

    public record Template(
        List<Piece> pieces
    ) {
        public Template {
            pieces = List.copyOf(pieces);
        }

        public Text render(
            PlaceholderLookup lookup,
            PlaceholderContext context,
            ExpressionRuntime runtime,
            Map<String, Value> variables
        ) {
            List<Span> spans = new ArrayList<>();
            long length = 0;
            for (var piece : pieces) {
                String value = switch (piece) {
                case Literal l -> l.value();
                case Placeholder p -> lookup.cached(p.id(), context).orElse("");
                case Computed c ->
                    runtime.evaluate(c.expression(), variables).display();
                };
                length += value.length();
                if (length > 65536) {
                    throw new IllegalArgumentException("Rendered template too large");
                }
                spans.add(new Span(value, piece.style()));
            }
            return new Text(spans);
        }
    }

    /** Precompile a dynamic gradient. Callers render to a snapshot outside native ping handlers. */
    public record GradientTemplate(
        Template template,
        int start,
        int end
    ) {
        public GradientTemplate {
            Objects.requireNonNull(template);
            Text.Style.plain().color(start);
            Text.Style.plain().color(end);
        }

        public Text render(
            PlaceholderLookup lookup,
            PlaceholderContext context,
            ExpressionRuntime runtime,
            Map<String, Value> variables
        ) {
            Text text = template.render(lookup, context, runtime, variables);
            Text colors = Text.gradient(text.plain(), start, end, Text.Style.plain());
            var output = new ArrayList<Span>();
            int index = 0;
            for (var span : text.spans()) {
                for (int cp : span.content().codePoints().toArray()) {
                    var color = colors.spans().get(index++);
                    output.add(
                        new Span(
                            new String(Character.toChars(cp)),
                            span.style().color(color.style().rgb())
                        )
                    );
                }
            }
            return new Text(output);
        }
    }

    public GradientTemplate compileGradient(
        String source,
        ExpressionSchema schema,
        Set<String> knownPlaceholders,
        int start,
        int end
    ) {
        return new GradientTemplate(compile(source, schema, knownPlaceholders), start, end);
    }

    public Template compile(String source, ExpressionSchema schema, Set<String> knownPlaceholders) {
        Objects.requireNonNull(source);
        if (source.length() > 32768) {
            throw new IllegalArgumentException("Template too long");
        }
        // Mask expressions before legacy parsing so '&' inside expressions is not formatting.
        List<String> tokens = new ArrayList<>();
        StringBuilder masked = new StringBuilder();
        if (source.indexOf('\uE000') >= 0 || source.indexOf('\uE001') >= 0) {
            throw new IllegalArgumentException("Reserved marker");
        }
        for (int i = 0; i < source.length();) {
            if (source.startsWith("${", i)) {
                int end = end(source, i + 2);
                String token = source.substring(i + 2, end);
                tokens.add(token);
                masked.append('\uE000').append(tokens.size() - 1).append('\uE001');
                i = end + 1;
            } else {
                masked.append(source.charAt(i++));
            }
        }
        List<Piece> pieces = new ArrayList<>();
        var parser = new ExpressionCompiler();
        for (var span : LegacyText.parse(masked.toString()).spans()) {
            String s = span.content();
            int i = 0;
            while (i < s.length()) {
                int start = s.indexOf('\uE000', i);
                if (start < 0) {
                    pieces.add(new Literal(s.substring(i), span.style()));
                    break;
                }
                if (start > i) {
                    pieces.add(new Literal(s.substring(i, start), span.style()));
                }
                int end = s.indexOf('\uE001', start);
                if (end < 0) {
                    throw new IllegalArgumentException("Invalid template marker");
                }
                String token = tokens.get(Integer.parseInt(s.substring(start + 1, end)));
                if (token.startsWith("=")) {
                    pieces.add(
                        new Computed(parser.compile(token.substring(1), schema), span.style())
                    );
                } else {
                    if (!knownPlaceholders.contains(token)) {
                        throw new IllegalArgumentException("Unknown placeholder " + token);
                    }
                    pieces.add(new Placeholder(token, span.style()));
                }
                i = end + 1;
            }
        }
        return new Template(pieces);
    }

    private int end(String s, int start) {
        boolean quote = false, escape = false;
        for (int i = start; i < s.length(); i++) {
            char c = s.charAt(i);
            if (escape) {
                escape = false;
                continue;
            }
            if (quote && c == '\\') {
                escape = true;
                continue;
            }
            if (c == '"') {
                quote = !quote;
                continue;
            }
            if (!quote && c == '}') {
                return i;
            }
        }
        throw new IllegalArgumentException("Unclosed template value at " + start);
    }
}
