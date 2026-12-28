package me.blueslime.meteor.expressions.api;

import java.util.*;
import me.blueslime.meteor.expressions.api.Expression.Type;

public record ExpressionSchema(
    Map<String, Type> variables,
    Map<String, Function> functions
) {
    public ExpressionSchema {
        variables = Map.copyOf(variables);
        functions = Map.copyOf(functions);
    }

    public record Function(
        List<Type> parameters,
        Type result
    ) {
        public Function {
            parameters = List.copyOf(parameters);
            Objects.requireNonNull(result);
        }
    }

    public static ExpressionSchema standard(Map<String, Type> variables) {
        var unaryNumber = new Function(List.of(Type.NUMBER), Type.NUMBER);
        var binaryNumber = new Function(List.of(Type.NUMBER, Type.NUMBER), Type.NUMBER);
        var ternaryNumber = new Function(List.of(Type.NUMBER, Type.NUMBER, Type.NUMBER), Type.NUMBER);
        var binaryString = new Function(List.of(Type.STRING, Type.STRING), Type.BOOLEAN);
        var functions = new HashMap<String, Function>();
        for (String name : List.of(
            "abs",
            "sin",
            "cos",
            "tan",
            "sqrt",
            "floor",
            "ceil",
            "round",
            "rad",
            "deg"
        )) {
            functions.put(name, unaryNumber);
        }
        for (String name : List.of("min", "max", "pow", "atan2")) {
            functions.put(name, binaryNumber);
        }
        for (String name : List.of("clamp", "lerp")) {
            functions.put(name, ternaryNumber);
        }
        for (String name : List.of("contains", "startsWith", "endsWith", "equalsIgnoreCase")) {
            functions.put(name, binaryString);
        }
        functions.put("len", new Function(List.of(Type.STRING), Type.NUMBER));
        functions.put("lower", new Function(List.of(Type.STRING), Type.STRING));
        functions.put("upper", new Function(List.of(Type.STRING), Type.STRING));
        return new ExpressionSchema(variables, functions);
    }
}
