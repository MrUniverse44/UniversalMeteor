package me.blueslime.meteor.expressions.compiler;

import me.blueslime.meteor.expressions.api.*;
import me.blueslime.meteor.expressions.api.Expression.*;
import java.math.BigDecimal;
import java.util.*;

/** Bounded parser. No reflection, scripting, dynamic lookup or implicit conversions. */
public final class ExpressionCompiler {
    public Expression compile(String source, ExpressionSchema schema) {
        Objects.requireNonNull(source);
        Objects.requireNonNull(schema);
        if (source.length() > 8192) {
            throw new ExpressionException("Expression too long", 8192);
        }
        Parser p = new Parser(source, schema);
        Expression e = p.parse(0, 0);
        p.ws();
        if (p.i != source.length()) {
            throw p.error("Unexpected input");
        }
        return e;
    }

    private static final class Parser {
        final String s;
        final ExpressionSchema schema;
        int i, nodes;

        Parser(String s, ExpressionSchema schema) {
            this.s = s;
            this.schema = schema;
        }

        ExpressionException error(String msg) {
            return new ExpressionException(msg, i);
        }

        void ws() {
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
                i++;
            }
        }

        boolean take(String token) {
            ws();
            if (s.startsWith(token, i)) {
                i += token.length();
                return true;
            }
            return false;
        }

        void require(String token) {
            if (!take(token)) {
                throw error("Expected " + token);
            }
        }

        Expression node(Expression e) {
            if (++nodes > 256) {
                throw error("Too many nodes");
            }
            return e;
        }

        Expression parse(int min, int depth) {
            if (depth > 48) {
                throw error("Expression nesting limit");
            }
            Expression left = primary(depth);
            while (true) {
                ws();
                String op = operator();
                int precedence = priority(op);
                if (precedence < min || precedence == 0) {
                    return left;
                }
                i += op.length();
                Expression right = parse(precedence + 1, depth + 1);
                Type a = left.type(), b = right.type(), result;
                result = switch (op) {
                case "&&", "||" -> {
                    if (a != Type.BOOLEAN || b != a) {
                        throw error("Boolean operands required");
                    }
                    yield Type.BOOLEAN;
                }
                case "==", "!=" -> {
                    if (a != b) {
                        throw error("Incompatible equality operands");
                    }
                    yield Type.BOOLEAN;
                }
                case "<", "<=", ">", ">=" -> {
                    if (a != Type.NUMBER || b != a) {
                        throw error("Numeric operands required");
                    }
                    yield Type.BOOLEAN;
                }
                case "+" -> {
                    if (a != b || a == Type.BOOLEAN) {
                        throw error("Add compatible numbers or strings");
                    }
                    yield a;
                }
                default -> {
                    if (a != Type.NUMBER || b != a) {
                        throw error("Numeric operands required");
                    }
                    yield Type.NUMBER;
                }
                };
                left = node(new Binary(op, left, right, result));
            }
        }

        String operator() {
            for (String op : List.of(
                "||",
                "&&",
                "==",
                "!=",
                "<=",
                ">=",
                "<",
                ">",
                "+",
                "-",
                "*",
                "/",
                "%"
            )) {
                if (s.startsWith(op, i)) {
                    return op;
                }
            }
            return "";
        }

        int priority(String op) {
            return switch (op) {
            case "||" -> 1;
            case "&&" -> 2;
            case "==", "!=" -> 3;
            case "<", ">", "<=", ">=" -> 4;
            case "+", "-" -> 5;
            case "*", "/", "%" -> 6;
            default -> 0;
            };
        }

        Expression primary(int depth) {
            ws();
            if (i == s.length()) {
                throw error("Expected expression");
            }
            if (take("(")) {
                Expression e = parse(0, depth + 1);
                require(")");
                return e;
            }
            if (take("!")) {
                Expression e = parse(7, depth + 1);
                if (e.type() != Type.BOOLEAN) {
                    throw error("Boolean operand required");
                }
                return node(new Unary("!", e, Type.BOOLEAN));
            }
            if (take("-")) {
                Expression e = parse(7, depth + 1);
                if (e.type() != Type.NUMBER) {
                    throw error("Numeric operand required");
                }
                return node(new Unary("-", e, Type.NUMBER));
            }
            char c = s.charAt(i);
            if (c == '"') {
                i++;
                StringBuilder b = new StringBuilder();
                while (i < s.length()) {
                    char x = s.charAt(i++);
                    if (x == '"') {
                        return node(new Literal(Value.of(b.toString())));
                    }
                    if (x == '\\') {
                        if (i == s.length()) {
                            throw error("Unfinished escape");
                        }
                        x = switch (s.charAt(i++)) {
                        case 'n' -> '\n';
                        case 't' -> '\t';
                        case '"' -> '"';
                        case '\\' -> '\\';
                        default -> throw error("Invalid escape");
                        };
                    }
                    b.append(x);
                }
                throw error("Unterminated string");
            }
            if (c >= '0' && c <= '9') {
                int start = i;
                while (i < s.length()
                    && ((s.charAt(i) >= '0' && s.charAt(i) <= '9') || s.charAt(i) == '.')) {
                    i++;
                }
                try {
                    return node(new Literal(Value.of(new BigDecimal(s.substring(start, i)))));
                } catch (IllegalArgumentException e) {
                    throw error("Invalid number");
                }
            }
            if (Character.isLetter(c) || c == '_') {
                int start = i++;
                while (i < s.length()
                    && (Character.isLetterOrDigit(s.charAt(i))
                        || s.charAt(i) == '_'
                        || s.charAt(i) == '.')) {
                    i++;
                }
                String name = s.substring(start, i);
                if (name.equals("true") || name.equals("false")) {
                    return node(new Literal(Value.of(Boolean.parseBoolean(name))));
                }
                if (take("(")) {
                    var f = schema.functions().get(name);
                    if (f == null) {
                        throw error("Unknown function " + name);
                    }
                    List<Expression> args = new ArrayList<>();
                    if (!take(")")) {
                        do {
                            args.add(parse(0, depth + 1));
                        } while (take(","));
                        require(")");
                    }
                    if (!args.stream().map(Expression::type).toList().equals(f.parameters())) {
                        throw error("Invalid function arguments");
                    }
                    return node(new Call(name, args, f.result()));
                }
                Type type = schema.variables().get(name);
                if (type == null) {
                    throw error("Unknown variable " + name);
                }
                return node(new Variable(name, type));
            }
            throw error("Unexpected token");
        }
    }
}
