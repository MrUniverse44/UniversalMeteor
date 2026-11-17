package me.blueslime.meteor.paper.extras.runtime.value;

import me.blueslime.meteor.paper.extras.runtime.RuntimeValue;
import me.blueslime.meteor.paper.extras.runtime.context.ExecutionContext;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public final class RuntimeValueCompiler {

    private final RuntimeTextResolver textResolver;

    public RuntimeValueCompiler(
            RuntimeTextResolver textResolver
    ) {
        this.textResolver =
                Objects.requireNonNull(
                        textResolver,
                        "textResolver"
                );
    }

    public RuntimeValue<String> compileString(
            String input
    ) {
        String source =
                input == null
                        ? ""
                        : input;

        CompiledTemplate template =
                CompiledTemplate.compile(
                        source
                );

        boolean externalDynamic =
                source.indexOf('%') >= 0;

        if (
                !template.dynamic() &&
                        !externalDynamic
        ) {
            return context ->
                    source;
        }

        return context -> {
            String intermediate =
                    template.resolve(
                            context
                    );

            if (!externalDynamic) {
                return intermediate;
            }

            return textResolver.resolve(
                    intermediate,
                    context
            );
        };
    }

    public RuntimeValue<Double> compileDouble(
            String input
    ) {
        if (
                input == null ||
                        input.isBlank()
        ) {
            throw new IllegalArgumentException(
                    "Numeric expression cannot be empty"
            );
        }

        NumericExpression expression =
                new ExpressionParser(
                        input,
                        textResolver
                ).parse();

        // Fold completely constant expressions during compilation. Dynamic
        // expressions retain a pre-parsed AST and never re-tokenize at runtime.
        if (!dynamicNumber(input)) {
            try {
                double constant = finite(expression.resolve(null), input);
                return context -> constant;
            } catch (Exception error) {
                throw new IllegalArgumentException("Invalid constant numeric expression: " + input, error);
            }
        }
        return context -> finite(expression.resolve(context), input);
    }

    private static boolean dynamicNumber(String input) {
        // A modulo operator does not imply PlaceholderAPI resolution.
        return input.contains("${") || java.util.regex.Pattern
                .compile("%[A-Za-z0-9_:.\\-]+%")
                .matcher(input).find();
    }

    private static double finite(double value, String source) {
        if (!Double.isFinite(value)) {
            throw new ArithmeticException("Non-finite numeric expression: " + source);
        }
        return value;
    }

    public RuntimeValue<Double> compileDouble(
            String input,
            double fallback
    ) {
        if (
                input == null ||
                        input.isBlank()
        ) {
            return context ->
                    fallback;
        }

        return compileDouble(
                input
        );
    }

    public RuntimeValue<Integer> compileInt(
            String input
    ) {
        RuntimeValue<Double> compiled =
                compileDouble(
                        input
                );

        return context ->
                (int) Math.round(
                        compiled.resolve(
                                context
                        )
                );
    }

    public RuntimeValue<Integer> compileInt(
            String input,
            int fallback
    ) {
        if (
                input == null ||
                        input.isBlank()
        ) {
            return context ->
                    fallback;
        }

        return compileInt(
                input
        );
    }

    public RuntimeValue<Long> compileLong(
            String input
    ) {
        RuntimeValue<Double> compiled =
                compileDouble(
                        input
                );

        return context ->
                Math.round(
                        compiled.resolve(
                                context
                        )
                );
    }

    public RuntimeValue<Duration> compileDuration(String input) {
        if (input == null || input.isBlank()) return context -> Duration.ZERO;
        String trimmed = input.trim();
        // Numeric arithmetic with a unit, e.g. (4 * 50)ms, ${duration}*2t.
        java.util.regex.Matcher unit = java.util.regex.Pattern.compile(
            "(?i)^(.+?)(ns|us|µs|ms|ticks|tick|t|seconds|second|secs|sec|s|minutes|minute|mins|min|m|hours|hour|h)$"
        ).matcher(trimmed);
        if (unit.matches()) {
            String numeric = unit.group(1).trim();
            String suffix = unit.group(2);
            try {
                RuntimeValue<Double> expression = compileDouble(numeric);
                // Fail at compile time for fully static formulas.
                if (!dynamicNumber(numeric)) {
                    try {
                        Duration constant = DurationParser.parse(expression.resolve(null) + suffix);
                        return context -> constant;
                    } catch (Exception error) {
                        throw new IllegalArgumentException("Invalid constant duration expression: " + input, error);
                    }
                }
                return context -> DurationParser.parse(expression.resolve(context) + suffix);
            } catch (IllegalArgumentException invalidExpression) {
                // Preserve compatibility with existing duration literals.
                if (!dynamicNumber(numeric)) throw invalidExpression;
            }
        }
        boolean dynamic = trimmed.contains("${") || trimmed.indexOf('%') >= 0;
        if (!dynamic) {
            Duration constant = DurationParser.parse(trimmed);
            return context -> constant;
        }
        RuntimeValue<String> string = compileString(trimmed);
        return context -> DurationParser.parse(string.resolve(context));
    }

    /*
     * --------------------------------------------------------------------
     * Text template
     * --------------------------------------------------------------------
     */

    private record CompiledTemplate(
            List<TemplatePart> parts,
            boolean dynamic
    ) {

        private static CompiledTemplate compile(
                String source
        ) {
            List<TemplatePart> parts =
                    new ArrayList<>();

            int index =
                    0;

            int literalStart =
                    0;

            boolean dynamic =
                    false;

            while (
                    index < source.length()
            ) {
                if (
                        source.charAt(index) == '$' &&
                                index + 1 < source.length() &&
                                source.charAt(
                                        index + 1
                                ) == '{'
                ) {
                    int end =
                            source.indexOf(
                                    '}',
                                    index + 2
                            );

                    if (end < 0) {
                        throw new IllegalArgumentException(
                                "Missing '}' in runtime variable: "
                                        + source
                        );
                    }

                    if (
                            literalStart <
                                    index
                    ) {
                        parts.add(
                                new LiteralPart(
                                        source.substring(
                                                literalStart,
                                                index
                                        )
                                )
                        );
                    }

                    String key =
                            source.substring(
                                    index + 2,
                                    end
                            ).trim();

                    if (key.isEmpty()) {
                        throw new IllegalArgumentException(
                                "Runtime variable name cannot be empty"
                        );
                    }

                    parts.add(
                            new ScopePart(
                                    key
                            )
                    );

                    dynamic =
                            true;

                    index =
                            end + 1;

                    literalStart =
                            index;

                    continue;
                }

                index++;
            }

            if (
                    literalStart <
                            source.length()
            ) {
                parts.add(
                        new LiteralPart(
                                source.substring(
                                        literalStart
                                )
                        )
                );
            }

            if (parts.isEmpty()) {
                parts =
                        List.of(
                                new LiteralPart(
                                        source
                                )
                        );
            }

            return new CompiledTemplate(
                    List.copyOf(
                            parts
                    ),
                    dynamic
            );
        }

        private String resolve(
                ExecutionContext context
        ) {
            if (!dynamic) {
                return ((LiteralPart) parts.getFirst())
                        .value();
            }

            StringBuilder builder =
                    new StringBuilder();

            for (
                    TemplatePart part :
                    parts
            ) {
                part.append(
                        builder,
                        context
                );
            }

            return builder.toString();
        }
    }

    private sealed interface TemplatePart
            permits LiteralPart, ScopePart {

        void append(
                StringBuilder output,
                ExecutionContext context
        );
    }

    private record LiteralPart(
            String value
    ) implements TemplatePart {

        @Override
        public void append(
                StringBuilder output,
                ExecutionContext context
        ) {
            output.append(
                    value
            );
        }
    }

    private record ScopePart(
            String key
    ) implements TemplatePart {

        @Override
        public void append(
                StringBuilder output,
                ExecutionContext context
        ) {
            Object value = context.scope().get(key);
            if (value == null) value = context.variables().get(key);

            if (value == null) {
                throw new IllegalStateException(
                        "Runtime variable '${"
                                + key
                                + "}' does not exist"
                );
            }

            output.append(
                    value
            );
        }
    }

    /*
     * --------------------------------------------------------------------
     * Numeric expression
     * --------------------------------------------------------------------
     */

    @FunctionalInterface
    private interface NumericExpression {
        double resolve(ExecutionContext context) throws Exception;
    }

    private record NumericConstant(double value) implements NumericExpression {
        public double resolve(ExecutionContext context) { return value; }
    }

    // Partial constant folding: a dynamic expression such as
    // ${location_x} + cos(pi * 4 * 20/80) evaluates cos(...) during
    // compilation, and only adds the contextual coordinate per dispatch.
    private static NumericExpression unary(NumericExpression arg,
                                            java.util.function.DoubleUnaryOperator op) {
        if (arg instanceof NumericConstant value)
            return new NumericConstant(op.applyAsDouble(value.value()));
        return context -> op.applyAsDouble(arg.resolve(context));
    }

    private static NumericExpression binary(NumericExpression left, NumericExpression right,
                                             java.util.function.DoubleBinaryOperator op) {
        if (left instanceof NumericConstant a && right instanceof NumericConstant b)
            return new NumericConstant(op.applyAsDouble(a.value(), b.value()));
        return context -> op.applyAsDouble(left.resolve(context), right.resolve(context));
    }

    private static NumericExpression function(String name, java.util.List<NumericExpression> args) {
        boolean constant = args.stream().allMatch(NumericConstant.class::isInstance);
        if (constant) {
            double a = ((NumericConstant) args.get(0)).value();
            double b = args.size() > 1 ? ((NumericConstant) args.get(1)).value() : 0;
            double c = args.size() > 2 ? ((NumericConstant) args.get(2)).value() : 0;
            return new NumericConstant(evaluateFunction(name, a, b, c));
        }
        return context -> {
            double a = args.get(0).resolve(context);
            double b = args.size() > 1 ? args.get(1).resolve(context) : 0;
            double c = args.size() > 2 ? args.get(2).resolve(context) : 0;
            return evaluateFunction(name, a, b, c);
        };
    }

    private static double evaluateFunction(String name, double a, double b, double c) {
        return switch (name) {
            case "sin" -> Math.sin(a);
            case "cos" -> Math.cos(a);
            case "tan" -> Math.tan(a);
            case "abs" -> Math.abs(a);
            case "sqrt" -> Math.sqrt(a);
            case "floor" -> Math.floor(a);
            case "ceil" -> Math.ceil(a);
            case "round" -> Math.rint(a);
            case "rad" -> Math.toRadians(a);
            case "deg" -> Math.toDegrees(a);
            case "min" -> Math.min(a, b);
            case "max" -> Math.max(a, b);
            case "pow" -> Math.pow(a, b);
            case "atan2" -> Math.atan2(a, b);
            case "clamp" -> Math.max(b, Math.min(c, a));
            case "lerp" -> a + (b - a) * c;
            default -> throw new IllegalStateException(name);
        };
    }

    private static final class ExpressionParser {

        private final RuntimeTextResolver textResolver;

        private final String source;

        private int index;

        private ExpressionParser(
                String source,
                RuntimeTextResolver textResolver
        ) {
            this.source =
                    source;

            this.textResolver =
                    textResolver;
        }

        private NumericExpression parse() {
            NumericExpression expression =
                    parseExpression();

            skipWhitespace();

            if (
                    index !=
                            source.length()
            ) {
                throw error(
                        "Unexpected token"
                );
            }

            return expression;
        }

        private NumericExpression parseExpression() {
            NumericExpression left = parseTerm();
            while (true) {
                skipWhitespace();
                if (match('+')) left = binary(left, parseTerm(), (a, b) -> a + b);
                else if (match('-')) left = binary(left, parseTerm(), (a, b) -> a - b);
                else return left;
            }
        }

        private NumericExpression parseTerm() {
            NumericExpression left = parseUnary();
            while (true) {
                skipWhitespace();
                if (match('*')) left = binary(left, parseUnary(), (a, b) -> a * b);
                else if (match('/')) left = binary(left, parseUnary(), (a, b) -> {
                    if (b == 0) throw new ArithmeticException("Division by zero: " + source);
                    return a / b;
                });
                else if (match('%')) left = binary(left, parseUnary(), (a, b) -> {
                    if (b == 0) throw new ArithmeticException("Modulo by zero: " + source);
                    return a % b;
                });
                else return left;
            }
        }

        private NumericExpression parseUnary() {
            skipWhitespace();
            if (match('+')) return parseUnary();
            if (match('-')) return unary(parseUnary(), value -> -value);
            return parsePrimary();
        }

        private NumericExpression parsePrimary() {
            skipWhitespace();

            if (match('(')) {
                NumericExpression nested =
                        parseExpression();

                skipWhitespace();

                if (!match(')')) {
                    throw error(
                            "Missing ')'"
                    );
                }

                return nested;
            }

            if (peek('%')) {
                return parsePlaceholder();
            }

            if (
                    peek('$') &&
                            peekNext('{')
            ) {
                return parseScopeVariable();
            }

            if (
                    Character.isDigit(
                            current()
                    ) ||
                            peek('.')
            ) {
                return parseNumber();
            }

            // Mathematical functions are parsed once and evaluated without
            // reparsing. Never evaluate user-provided Java or script code.
            if (Character.isLetter(current())) {
                int start = index;
                while (index < source.length() && Character.isLetter(source.charAt(index))) index++;
                String name = source.substring(start, index).toLowerCase(java.util.Locale.ROOT);
                if (name.equals("pi")) return new NumericConstant(Math.PI);
                if (name.equals("e")) return new NumericConstant(Math.E);
                skipWhitespace();
                if (!match('(')) throw error("Expected '(' after function " + name);
                java.util.ArrayList<NumericExpression> args = new java.util.ArrayList<>(3);
                skipWhitespace();
                if (!match(')')) {
                    do {
                        args.add(parseExpression());
                        if (args.size() > 3) throw error("Too many function arguments");
                        skipWhitespace();
                        if (match(')')) break;
                        if (!match(',')) throw error("Expected ',' or ')' in " + name);
                    } while (true);
                }
                int arity = switch (name) {
                    case "sin", "cos", "tan", "abs", "sqrt", "floor", "ceil", "round", "rad", "deg" -> 1;
                    case "min", "max", "pow", "atan2" -> 2;
                    case "clamp", "lerp" -> 3;
                    default -> throw error("Unknown numeric function: " + name);
                };
                if (args.size() != arity) throw error("Expected " + arity + " arguments for " + name);
                return function(name, args);
            }
            throw error("Expected number, placeholder, variable or '('");
        }

        private NumericExpression parseNumber() {
            int start =
                    index;

            boolean exponent =
                    false;

            while (
                    index <
                            source.length()
            ) {
                char character =
                        source.charAt(
                                index
                        );

                if (
                        Character.isDigit(
                                character
                        ) ||
                                character == '.'
                ) {
                    index++;
                    continue;
                }

                if (
                        (character == 'e' ||
                                character == 'E') &&
                                !exponent
                ) {
                    exponent =
                            true;

                    index++;

                    if (
                            index <
                                    source.length() &&
                                    (
                                            source.charAt(index) == '+' ||
                                                    source.charAt(index) == '-'
                                    )
                    ) {
                        index++;
                    }

                    continue;
                }

                break;
            }

            String value =
                    source.substring(
                            start,
                            index
                    );

            double constant;

            try {
                constant =
                        Double.parseDouble(
                                value
                        );

            } catch (
                    NumberFormatException exception
            ) {
                throw error(
                        "Invalid number '"
                                + value
                                + "'"
                );
            }

            return new NumericConstant(constant);
        }

        private NumericExpression parsePlaceholder() {
            int start =
                    index;

            index++;

            int end =
                    source.indexOf(
                            '%',
                            index
                    );

            if (end < 0) {
                throw error(
                        "Missing closing '%' for placeholder"
                );
            }

            index =
                    end + 1;

            String placeholder =
                    source.substring(
                            start,
                            index
                    );

            return context -> {
                String resolved =
                        textResolver.resolve(
                                placeholder,
                                context
                        );

                if (
                        resolved == null ||
                                resolved.isBlank()
                ) {
                    throw new IllegalStateException(
                            "Placeholder "
                                    + placeholder
                                    + " resolved to an empty value"
                    );
                }

                try {
                    return Double.parseDouble(
                            resolved.trim()
                    );

                } catch (
                        NumberFormatException exception
                ) {
                    throw new IllegalStateException(
                            "Placeholder "
                                    + placeholder
                                    + " resolved to non-numeric value '"
                                    + resolved
                                    + "'",
                            exception
                    );
                }
            };
        }

        private NumericExpression parseScopeVariable() {
            index +=
                    2;

            int end =
                    source.indexOf(
                            '}',
                            index
                    );

            if (end < 0) {
                throw error(
                        "Missing '}' for runtime variable"
                );
            }

            String key =
                    source.substring(
                            index,
                            end
                    ).trim();

            index =
                    end + 1;

            if (key.isEmpty()) {
                throw error(
                        "Runtime variable name cannot be empty"
                );
            }

            return context -> {
                Object value = context.scope().get(key);
                if (value == null) value = context.variables().get(key);

                if (value == null) {
                    throw new IllegalStateException(
                            "Runtime variable '${"
                                    + key
                                    + "}' does not exist"
                    );
                }

                if (
                        value instanceof Number number
                ) {
                    return number.doubleValue();
                }

                try {
                    return Double.parseDouble(
                            value
                                    .toString()
                                    .trim()
                    );

                } catch (
                        NumberFormatException exception
                ) {
                    throw new IllegalStateException(
                            "Runtime variable '${"
                                    + key
                                    + "}' is not numeric: "
                                    + value,
                            exception
                    );
                }
            };
        }

        private void skipWhitespace() {
            while (
                    index <
                            source.length() &&
                            Character.isWhitespace(
                                    source.charAt(
                                            index
                                    )
                            )
            ) {
                index++;
            }
        }

        private boolean match(
                char expected
        ) {
            if (
                    index >=
                            source.length() ||
                            source.charAt(
                                    index
                            ) !=
                                    expected
            ) {
                return false;
            }

            index++;

            return true;
        }

        private boolean peek(
                char expected
        ) {
            return index <
                    source.length() &&
                    source.charAt(
                            index
                    ) ==
                            expected;
        }

        private boolean peekNext(
                char expected
        ) {
            return index + 1 <
                    source.length() &&
                    source.charAt(
                            index + 1
                    ) ==
                            expected;
        }

        private char current() {
            if (
                    index >=
                            source.length()
            ) {
                return '\0';
            }

            return source.charAt(
                    index
            );
        }

        private boolean startsWithIgnoreCase(
                String value
        ) {
            return source.regionMatches(
                    true,
                    index,
                    value,
                    0,
                    value.length()
            );
        }

        private IllegalArgumentException error(
                String message
        ) {
            return new IllegalArgumentException(
                    message
                            + " at position "
                            + index
                            + " in expression '"
                            + source
                            + "'"
            );
        }
    }
}