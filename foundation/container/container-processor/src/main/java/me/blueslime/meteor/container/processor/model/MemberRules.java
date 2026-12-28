package me.blueslime.meteor.container.processor.model;

/** Compiler- and PSI-independent local signature rules shared with the IDE plugin. */
public final class MemberRules {
    private MemberRules() {}

    public static String injectedField(boolean isStatic, boolean isFinal) {
        return isStatic || isFinal ? "@Implement requires a non-static, non-final field" : null;
    }

    public static String injectedMethod(boolean isStatic, boolean returnsVoid) {
        return isStatic || !returnsVoid
            ? "@Implement method must be an instance void method"
            : null;
    }

    public static String identifierArity(String identifier, int parameters) {
        return !identifier.isEmpty() && parameters != 1
            ? "A constructor/method identifier requires exactly one parameter"
            : null;
    }

    public static String registeredMethod(boolean invalidReturn, int parameters) {
        return invalidReturn || parameters != 0
            ? "@Register requires a no-argument, non-void method"
            : null;
    }

    public static String serviceType(boolean invalid) {
        return invalid ? "Void is not a service contract" : null;
    }

    public static String constructorAmbiguity(int explicit, int annotatedParameters) {
        if (explicit > 1) {
            return "Multiple @Implement constructors";
        }
        if (explicit == 0 && annotatedParameters > 1) {
            return "Ambiguous injectable constructors";
        }
        return null;
    }
}
