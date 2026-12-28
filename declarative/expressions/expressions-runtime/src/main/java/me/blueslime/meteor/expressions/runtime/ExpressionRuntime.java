package me.blueslime.meteor.expressions.runtime;

import me.blueslime.meteor.expressions.api.Expression;
import me.blueslime.meteor.expressions.api.Expression.*;
import java.math.*;
import java.util.*;
import java.util.function.Function;

/** Evaluate against detached values and explicit trusted functions only. */
public final class ExpressionRuntime {
    private final Map<String, Function<List<Value>, Value>> functions;

    public ExpressionRuntime(Map<String, Function<List<Value>, Value>> functions) {
        this.functions = Map.copyOf(functions);
    }

    public static ExpressionRuntime standard() {
        var fn = new HashMap<String, Function<List<Value>, Value>>();
        fn.put("min", a -> Value.of(a.get(0).number().min(a.get(1).number())));
        fn.put("max", a -> Value.of(a.get(0).number().max(a.get(1).number())));
        fn.put("abs", a -> Value.of(a.getFirst().number().abs()));
        fn.put(
            "len",
            a -> Value.of(
                BigDecimal.valueOf(
                    a.getFirst()
                        .string()
                        .codePointCount(
                            0,
                            a.getFirst().string().length()
                        )
                )
            )
        );
        fn.put("lower", a -> Value.of(a.getFirst().string().toLowerCase(Locale.ROOT)));
        fn.put("upper", a -> Value.of(a.getFirst().string().toUpperCase(Locale.ROOT)));
        fn.put("contains", a -> Value.of(a.get(0).string().contains(a.get(1).string())));
        fn.put("startsWith", a -> Value.of(a.get(0).string().startsWith(a.get(1).string())));
        fn.put("endsWith", a -> Value.of(a.get(0).string().endsWith(a.get(1).string())));
        fn.put(
            "equalsIgnoreCase",
            a -> Value.of(a.get(0).string().equalsIgnoreCase(a.get(1).string()))
        );
        fn.put("sin", a -> finite(StrictMath.sin(number(a, 0))));
        fn.put("cos", a -> finite(StrictMath.cos(number(a, 0))));
        fn.put("tan", a -> finite(StrictMath.tan(number(a, 0))));
        fn.put("sqrt", a -> finite(StrictMath.sqrt(number(a, 0))));
        fn.put("rad", a -> finite(StrictMath.toRadians(number(a, 0))));
        fn.put("deg", a -> finite(StrictMath.toDegrees(number(a, 0))));
        fn.put("floor", a -> Value.of(a.get(0).number().setScale(0, RoundingMode.FLOOR)));
        fn.put("ceil", a -> Value.of(a.get(0).number().setScale(0, RoundingMode.CEILING)));
        fn.put("round", a -> Value.of(a.get(0).number().setScale(0, RoundingMode.HALF_EVEN)));
        fn.put("pow", a -> finite(StrictMath.pow(number(a, 0), number(a, 1))));
        fn.put("atan2", a -> finite(StrictMath.atan2(number(a, 0), number(a, 1))));
        fn.put(
            "clamp",
            a -> {
                var low = a.get(1).number();
                var high = a.get(2).number();
                if (low.compareTo(high) > 0) {
                    throw new IllegalArgumentException("Invalid clamp bounds");
                }
                return Value.of(a.get(0).number().max(low).min(high));
            }
        );
        fn.put(
            "lerp",
            a -> {
                var start = a.get(0).number();
                return Value.of(
                    start.add(
                        a.get(1)
                            .number()
                            .subtract(start, MathContext.DECIMAL128)
                            .multiply(a.get(2).number(), MathContext.DECIMAL128),
                        MathContext.DECIMAL128
                    )
                );
            }
        );
        return new ExpressionRuntime(fn);
    }

    private static double number(List<Value> values, int index) {
        double n = values.get(index).number().doubleValue();
        if (!Double.isFinite(n)) {
            throw new IllegalArgumentException("Non-finite function input");
        }
        return n;
    }

    private static Value finite(double value) {
        if (!Double.isFinite(value)) {
            throw new IllegalArgumentException("Non-finite function result");
        }
        return Value.of(BigDecimal.valueOf(value));
    }

    public Value evaluate(Expression tree, Map<String, Value> variables) {
        return eval(tree, Map.copyOf(variables), new int[] { 512 }, 0);
    }

    private Value eval(Expression e, Map<String, Value> vars, int[] budget, int depth) {
        if (--budget[0] < 0 || depth > 256) {
            throw new IllegalArgumentException("Evaluation limit");
        }
        Value result = switch (e) {
        case Literal l -> l.value();
        case Variable v ->
            Objects.requireNonNull(
                vars.get(v.name()),
                "Missing variable " + v.name()
            );
        case Unary u -> {
            var a = eval(u.operand(), vars, budget, depth + 1);
            yield switch (u.operator()) {
            case "!" -> Value.of(!a.bool());
            case "-" -> Value.of(a.number().negate());
            default -> throw new IllegalArgumentException("Invalid unary operator");
            };
        }
        case Binary b -> {
            var a = eval(b.left(), vars, budget, depth + 1);
            if (b.operator().equals("&&") && !a.bool()) {
                yield Value.of(false);
            }
            if (b.operator().equals("||") && a.bool()) {
                yield Value.of(true);
            }
            yield binary(b.operator(), a, eval(b.right(), vars, budget, depth + 1));
        }
        case Call c -> {
            var fn = Objects.requireNonNull(
                functions.get(c.name()),
                "Unregistered function " + c.name()
            );
            var args = new ArrayList<Value>();
            for (var arg : c.arguments()) {
                args.add(eval(arg, vars, budget, depth + 1));
            }
            yield Objects.requireNonNull(fn.apply(List.copyOf(args)));
        }
        };
        if (result.type() != e.type()) {
            throw new IllegalArgumentException("Wrong evaluated type");
        }
        return result;
    }

    private Value binary(String op, Value a, Value b) {
        if (a.type() != b.type()) {
            throw new IllegalArgumentException("Incompatible values");
        }
        if (op.equals("==") || op.equals("!=")) {
            boolean eq = a.type() == Type.NUMBER
                ? a.number().compareTo(b.number()) == 0
                : a.value().equals(b.value());
            return Value.of(op.equals("==") == eq);
        }
        if (op.equals("&&") || op.equals("||")) {
            return Value.of(op.equals("&&") ? a.bool() && b.bool() : a.bool() || b.bool());
        }
        if (op.equals("+") && a.type() == Type.STRING) {
            return Value.of(a.string() + b.string());
        }
        var x = a.number();
        var y = b.number();
        var mc = MathContext.DECIMAL128;
        return switch (op) {
        case "+" -> Value.of(x.add(y, mc));
        case "-" -> Value.of(x.subtract(y, mc));
        case "*" -> Value.of(x.multiply(y, mc));
        case "/" -> Value.of(x.divide(y, mc));
        case "%" -> Value.of(x.remainder(y, mc));
        case "<" -> Value.of(x.compareTo(y) < 0);
        case "<=" -> Value.of(x.compareTo(y) <= 0);
        case ">" -> Value.of(x.compareTo(y) > 0);
        case ">=" -> Value.of(x.compareTo(y) >= 0);
        default -> throw new IllegalArgumentException("Invalid binary operator");
        };
    }
}
