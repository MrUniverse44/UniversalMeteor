package me.blueslime.meteor.expressions.api;

import java.util.*;
import java.math.BigDecimal;

/** Immutable, typed, SDK-free expression tree. */
public sealed interface Expression
    permits Expression.Literal,
    Expression.Variable,
    Expression.Unary,
    Expression.Binary,
    Expression.Call {
    enum Type {
        BOOLEAN,
        NUMBER,
        STRING
    }

    Type type();

    record Value(
        Type type,
        Object value
    ) {
        public Value {
            Objects.requireNonNull(type);
            Objects.requireNonNull(value);
            if (!(switch (type) {
            case BOOLEAN -> value instanceof Boolean;
            case NUMBER -> value instanceof BigDecimal;
            case STRING -> value instanceof String;
            })) {
                throw new IllegalArgumentException("Wrong value type: " + type);
            }
            if (value instanceof BigDecimal n
                && (n.precision() > 256 || Math.abs((long) n.scale()) > 256)) {
                throw new IllegalArgumentException("Number outside bounds");
            }
            if (value instanceof String s && s.length() > 16384) {
                throw new IllegalArgumentException("String outside bounds");
            }
        }

        public static Value of(boolean v) {
            return new Value(Type.BOOLEAN, v);
        }

        public static Value of(BigDecimal v) {
            return new Value(Type.NUMBER, v);
        }

        public static Value of(String v) {
            return new Value(Type.STRING, v);
        }

        public boolean bool() {
            return (Boolean) value;
        }

        public BigDecimal number() {
            return (BigDecimal) value;
        }

        public String string() {
            return (String) value;
        }

        public String display() {
            return type == Type.NUMBER
                ? number().stripTrailingZeros().toPlainString()
                : value.toString();
        }
    }

    record Literal(
        Value value
    ) implements Expression {
        public Literal {
            Objects.requireNonNull(value);
        }

        public Type type() {
            return value.type();
        }
    }

    record Variable(
        String name,
        Type type
    ) implements Expression {
        public Variable {
            Objects.requireNonNull(name);
            Objects.requireNonNull(type);
        }
    }

    record Unary(
        String operator,
        Expression operand,
        Type type
    ) implements Expression {
        public Unary {
            Objects.requireNonNull(operator);
            Objects.requireNonNull(operand);
            Objects.requireNonNull(type);
        }
    }

    record Binary(
        String operator,
        Expression left,
        Expression right,
        Type type
    )
        implements Expression {
        public Binary {
            Objects.requireNonNull(operator);
            Objects.requireNonNull(left);
            Objects.requireNonNull(right);
            Objects.requireNonNull(type);
        }
    }

    record Call(
        String name,
        List<Expression> arguments,
        Type type
    ) implements Expression {
        public Call {
            Objects.requireNonNull(name);
            arguments = List.copyOf(arguments);
            Objects.requireNonNull(type);
        }
    }
}
