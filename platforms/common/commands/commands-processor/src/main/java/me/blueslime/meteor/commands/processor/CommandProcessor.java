package me.blueslime.meteor.commands.processor;

import me.blueslime.meteor.commands.annotations.*;
import me.blueslime.meteor.commands.api.CommandNode;
import me.blueslime.meteor.core.api.NamespacedKey;

import java.io.IOException;
import java.util.*;
import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.ElementFilter;
import javax.tools.Diagnostic;

/**
 * Optional JSR 269 command validation and direct invocation generation. Private or generic command
 * declarations retain the prebound runtime fallback. No javac-internal APIs.
 */
@SupportedAnnotationTypes(
    {
        "me.blueslime.meteor.commands.annotations.Command",
        "me.blueslime.meteor.commands.annotations.Subcommand",
        "me.blueslime.meteor.commands.annotations.Executor"
    }
)
@SupportedSourceVersion(SourceVersion.RELEASE_25)
public final class CommandProcessor extends AbstractProcessor {
    private static final String PREFIX = "me.blueslime.meteor.commands.annotations.";
    private static final String API = "me.blueslime.meteor.commands.api.";
    private final Set<String> processed = new HashSet<>();

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        var nodes = new LinkedHashSet<TypeElement>();
        for (var e : round.getElementsAnnotatedWith(Command.class)) {
            if (e instanceof TypeElement t) {
                nodes.add(t);
            }
        }
        for (var e : round.getElementsAnnotatedWith(Subcommand.class)) {
            if (e instanceof TypeElement t) {
                nodes.add(t);
            }
        }
        for (var e : round.getElementsAnnotatedWith(Executor.class)) {
            if (e.getEnclosingElement() instanceof TypeElement t) {
                if (t.getAnnotation(Command.class) == null
                    && t.getAnnotation(Subcommand.class) == null) {
                    error(e, "@Executor requires @Command or @Subcommand on its declaring class");
                } else {
                    nodes.add(t);
                }
            }
        }
        for (var node : nodes) {
            String binary = processingEnv.getElementUtils().getBinaryName(node).toString();
            if (processed.add(binary)) {
                validate(node);
            }
        }
        return false;
    }

    private void validate(TypeElement type) {
        var root = type.getAnnotation(Command.class);
        var sub = type.getAnnotation(Subcommand.class);
        if (root != null && sub != null) {
            error(type, "Choose @Command or @Subcommand, not both");
            return;
        }
        boolean valid = true;
        if (type.getKind() != ElementKind.CLASS && type.getKind() != ElementKind.RECORD) {
            error(type, "Command node must be a concrete class or record");
            valid = false;
        }
        if (type.getModifiers().contains(Modifier.ABSTRACT)) {
            error(type, "Command node must not be abstract");
            valid = false;
        }
        try {
            String literal = root != null ? root.value() : sub.value();
            var builder = CommandNode.literal(literal)
                .aliases(root != null ? root.aliases() : sub.aliases())
                .permission(root != null ? root.permissions() : sub.permissions());
            if (root != null) {
                NamespacedKey.of(root.namespace(), CommandNode.normalizeLabel(literal));
            }
            var sources = root != null ? root.sources() : sub.sources();
            if (sources.length == 0) {
                throw new IllegalArgumentException("Empty allowed source set");
            }
        } catch (IllegalArgumentException ex) {
            error(type, ex.getMessage());
            valid = false;
        }

        List<TypeElement> children = children(type);
        if (!validateChildren(type, new LinkedHashSet<>(), new int[] { 0 })) {
            valid = false;
        }
        var methods = ElementFilter.methodsIn(type.getEnclosedElements()).stream()
            .filter(method -> method.getAnnotation(Executor.class) != null)
            .toList();
        if (methods.size() > 1) {
            error(type, "Exactly one @Executor per command node");
            return;
        }
        if (methods.isEmpty()) {
            var group = processingEnv.getElementUtils().getTypeElement(PREFIX + "CommandGroup");
            if (children.isEmpty()
                && !processingEnv.getTypeUtils().isAssignable(type.asType(), group.asType())) {
                error(type, "Empty command node; declare @Executor, children or CommandGroup");
            }
            return;
        }
        var method = methods.getFirst();
        if (method.getModifiers().contains(Modifier.STATIC)
            || method.getModifiers().contains(Modifier.ABSTRACT)
            || method.isVarArgs()) {
            error(method, "Executor must be an instance method with fixed arguments");
            valid = false;
        }
        String returned = method.getReturnType().toString();
        if (!Set.of("void", "java.lang.String", API + "CommandResult").contains(returned)) {
            error(method, "Executor return type must be void, String or CommandResult");
            valid = false;
        }
        var parameters = new ArrayList<Param>();
        var names = new HashSet<String>();
        boolean optional = false, greedy = false;
        for (var parameter : method.getParameters()) {
            var declaration = analyze(parameter);
            if (declaration == null) {
                valid = false;
                continue;
            }
            parameters.add(declaration);
            if (declaration.special() != null) {
                continue;
            }
            if (!names.add(declaration.name())) {
                error(parameter, "Duplicate command argument: " + declaration.name());
                valid = false;
            }
            if (optional && !declaration.optional()) {
                error(parameter, "Required argument follows optional: " + declaration.name());
                valid = false;
            }
            if (greedy) {
                error(parameter, "Greedy argument must be final");
                valid = false;
            }
            optional |= declaration.optional();
            greedy |= declaration.greedy();
        }
        if (valid && directAccessible(type, method, parameters)) {
            generate(type, method, parameters, returned);
        }
    }

    private List<TypeElement> children(TypeElement type) {
        for (var mirror : type.getAnnotationMirrors()) {
            String name = mirror.getAnnotationType().toString();
            if (!name.equals(PREFIX + "Command") && !name.equals(PREFIX + "Subcommand")) {
                continue;
            }
            for (var entry : processingEnv
                .getElementUtils()
                .getElementValuesWithDefaults(mirror)
                .entrySet()) {
                if (!entry.getKey().getSimpleName().contentEquals("children")) {
                    continue;
                }
                var result = new ArrayList<TypeElement>();
                for (var value : (List<?>) entry.getValue().getValue()) {
                    Object actual = ((AnnotationValue) value).getValue();
                    if (actual instanceof DeclaredType declared
                        && declared.asElement() instanceof TypeElement t) {
                        result.add(t);
                    }
                }
                return result;
            }
        }
        return List.of();
    }

    private boolean validateChildren(TypeElement type, Set<String> ancestors, int[] count) {
        String name = type.getQualifiedName().toString();
        if (++count[0] > 256 || ancestors.size() >= 32 || !ancestors.add(name)) {
            error(type, "Command class cycle or tree budget exceeded");
            return false;
        }
        boolean valid = true;
        var labels = new HashSet<String>();
        try {
            for (var child : children(type)) {
                var d = child.getAnnotation(Subcommand.class);
                if (d == null || child.getAnnotation(Command.class) != null) {
                    error(type, "Child requires only @Subcommand: " + child.getQualifiedName());
                    valid = false;
                    continue;
                }
                try {
                    var all = new ArrayList<String>();
                    all.add(d.value());
                    all.addAll(List.of(d.aliases()));
                    for (var label : all) {
                        if (!labels.add(CommandNode.normalizeLabel(label))) {
                            error(type, "Duplicate child route: " + label);
                            valid = false;
                        }
                    }
                } catch (IllegalArgumentException ex) {
                    error(child, ex.getMessage());
                    valid = false;
                }
                valid &= validateChildren(child, ancestors, count);
            }
        } finally {
            ancestors.remove(name);
        }
        return valid;
    }

    private record Param(
        VariableElement element,
        String special,
        String name,
        TypeMirror type,
        boolean optional,
        boolean wrapped,
        boolean greedy,
        String use,
        String dynamic,
        List<String> listed,
        String tooltip
    ) {}

    private Param analyze(VariableElement p) {
        TypeMirror declared = p.asType();
        String declaredName = declared.toString();
        boolean sender = p.getAnnotation(CommandSender.class) != null;
        if (sender && !declaredName.equals(API + "CommandSource")) {
            error(p, "@CommandSender requires detached CommandSource");
            return null;
        }
        if (sender || declaredName.equals(API + "CommandContext")) {
            return new Param(
                p,
                sender ? "source" : "context",
                null,
                declared,
                false,
                false,
                false,
                null,
                null,
                null,
                ""
            );
        }
        TypeMirror actual = declared;
        boolean wrapped = processingEnv
            .getTypeUtils()
            .erasure(actual)
            .toString()
            .equals("java.util.Optional");
        boolean optional = wrapped || p.getAnnotation(OptionalArgument.class) != null;
        if (wrapped) {
            if (!(actual instanceof DeclaredType generic)
                || generic.getTypeArguments().size() != 1) {
                error(p, "Optional argument requires a concrete generic value type");
                return null;
            }
            actual = generic.getTypeArguments().getFirst();
            if (actual.getKind() != TypeKind.ARRAY
                && (!(actual instanceof DeclaredType concrete)
                    || !concrete.getTypeArguments().isEmpty())) {
                error(p, "Optional argument requires a concrete generic value type");
                return null;
            }
        } else if (optional && actual.getKind().isPrimitive()) {
            error(p, "Optional primitive requires boxed type");
            return null;
        }
        if (actual.getKind().isPrimitive()) {
            if (!Set.of(
                TypeKind.BOOLEAN,
                TypeKind.INT,
                TypeKind.LONG,
                TypeKind.FLOAT,
                TypeKind.DOUBLE
            )
                .contains(actual.getKind())) {
                error(p, "Unsupported primitive argument type; use a registered boxed type");
                return null;
            }
            actual = processingEnv.getTypeUtils().boxedClass((PrimitiveType) actual).asType();
        }
        if (p.getAnnotation(Greedy.class) != null
            && !actual.toString().equals("java.lang.String")) {
            error(p, "Greedy argument must be String");
            return null;
        }
        var named = p.getAnnotation(me.blueslime.meteor.commands.annotations.Name.class);
        String name = (named == null ? p.getSimpleName().toString() : named.value())
            .replaceAll("([a-z0-9])([A-Z])", "$1-$2")
            .toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z][a-z0-9_-]{0,63}")) {
            error(p, "Invalid argument key: " + name);
            return null;
        }
        var listed = p.getAnnotation(Suggestions.class);
        var dynamic = p.getAnnotation(Suggestion.class);
        var use = p.getAnnotation(UseType.class);
        if (listed != null && dynamic != null) {
            error(p, "Choose one suggestion source per argument");
            return null;
        }
        if (dynamic != null && dynamic.value().isBlank() || use != null && use.value().isBlank()) {
            error(p, "Blank named argument or suggestion provider");
            return null;
        }
        return new Param(
            p,
            null,
            name,
            actual,
            optional,
            wrapped,
            p.getAnnotation(Greedy.class) != null,
            use == null ? null : use.value(),
            dynamic == null ? null : dynamic.value(),
            listed == null ? null : List.of(listed.value()),
            listed == null ? "" : listed.tooltip()
        );
    }

    private boolean directAccessible(
        TypeElement owner,
        ExecutableElement method,
        List<Param> params
    ) {
        if (method.getModifiers().contains(Modifier.PRIVATE)
            || !owner.getTypeParameters().isEmpty()
            || !method.getTypeParameters().isEmpty()) {
            return false;
        }
        String pkg = processingEnv.getElementUtils().getPackageOf(owner).getQualifiedName().toString();
        if (!accessible(owner.asType(), pkg)) {
            return false;
        }
        for (var param : params) {
            if (!accessible(param.element().asType(), pkg) || !accessible(param.type(), pkg)) {
                return false;
            }
        }
        return true;
    }

    private boolean accessible(TypeMirror type, String pkg) {
        if (type.getKind().isPrimitive()) {
            return true;
        }
        if (type instanceof ArrayType array) {
            return accessible(array.getComponentType(), pkg);
        }
        if (!(type instanceof DeclaredType declared)) {
            return false;
        }
        for (var argument : declared.getTypeArguments()) {
            if (!accessible(argument, pkg)) {
                return false;
            }
        }
        for (Element current = declared.asElement(); current instanceof TypeElement t; current = current
            .getEnclosingElement()) {
            if (t.getModifiers().contains(Modifier.PRIVATE)) {
                return false;
            }
            if (!t.getModifiers().contains(Modifier.PUBLIC)
                && !processingEnv
                    .getElementUtils()
                    .getPackageOf(t)
                    .getQualifiedName()
                    .contentEquals(pkg)) {
                return false;
            }
        }
        return true;
    }

    private void generate(
        TypeElement owner,
        ExecutableElement method,
        List<Param> parameters,
        String returned
    ) {
        var elements = processingEnv.getElementUtils();
        String pkg = elements.getPackageOf(owner).getQualifiedName().toString();
        String binary = elements.getBinaryName(owner).toString();
        String simple = binary.substring(pkg.isEmpty() ? 0 : pkg.length() + 1) + "__MeteorCommandExecutor";
        String generated = (pkg.isEmpty() ? "" : pkg + ".") + simple;
        var out = new StringBuilder();
        if (!pkg.isEmpty()) {
            out.append("package ").append(pkg).append(";\n");
        }
        out.append("@javax.annotation.processing.Generated(\"")
            .append(getClass().getName())
            .append("\")\n")
            .append("public final class ")
            .append(simple)
            .append(" implements ")
            .append(PREFIX)
            .append("GeneratedExecutor {\n")
            .append(" public ")
            .append(API)
            .append("CommandEndpoint bind(Object instance, ")
            .append(PREFIX)
            .append("ArgumentRegistry registry) {\n")
            .append("  ")
            .append(owner.getQualifiedName())
            .append(" target=(")
            .append(owner.getQualifiedName())
            .append(")instance;\n")
            .append("  var args=new ")
            .append(PREFIX)
            .append("GeneratedArguments(registry);\n");
        var invocation = new ArrayList<String>();
        int index = 0;
        for (var p : parameters) {
            if (p.special() != null) {
                invocation.add(p.special().equals("source") ? "context.source()" : "context");
                continue;
            }
            String key = "arg" + index++;
            String type = processingEnv.getTypeUtils().erasure(p.type()).toString();
            out.append("  var ")
                .append(key)
                .append("=args.add(")
                .append(quote(p.name()))
                .append(",")
                .append(type)
                .append(".class,")
                .append(p.optional())
                .append(",")
                .append(p.greedy())
                .append(",")
                .append(quote(p.use()))
                .append(",")
                .append(quote(p.dynamic()))
                .append(",")
                .append(
                    p.listed() == null
                        ? "null"
                        : "java.util.List.of("
                            + String.join(
                                ",",
                                p.listed().stream()
                                    .map(CommandProcessor::quote)
                                    .toList()
                            )
                            + ")"
                )
                .append(",")
                .append(quote(p.tooltip()))
                .append(");\n");
            String value = p.wrapped()
                ? "context.optional(" + key + ")"
                : p.optional()
                    ? "context.optional(" + key + ").orElse(null)"
                    : "context.argument(" + key + ")";
            // Explicit cast preserves overload selection, including int vs Integer.
            invocation.add("(" + p.element().asType() + ")(" + value + ")");
        }
        out.append("  return args.endpoint(")
            .append(PREFIX)
            .append("Executor.Lane.")
            .append(method.getAnnotation(Executor.class).value().name())
            .append(",context->{\n")
            .append("   try { ");
        String call = "target." + method.getSimpleName() + "(" + String.join(",", invocation) + ")";
        if (returned.equals("void")) {
            out.append(call).append(";return ").append(API).append("CommandResult.success();");
        } else {
            out.append("return ")
                .append(PREFIX)
                .append("GeneratedArguments.result(")
                .append(call)
                .append(");");
        }
        out.append(
            " }catch(Error|Exception e){throw e;}catch(Throwable cause){throw new IllegalStateException(\"Command executor failed\",cause);}\n"
        )
            .append("  });\n }\n}\n");
        try (var writer = processingEnv.getFiler().createSourceFile(generated, owner).openWriter()) {
            writer.write(out.toString());
        } catch (IOException e) {
            error(owner, "Cannot generate command companion: " + e.getMessage());
        }
    }

    private static String quote(String value) {
        if (value == null) {
            return "null";
        }
        var out = new StringBuilder("\"");
        for (char c : value.toCharArray()) {
            switch (c) {
            case '\\' -> out.append("\\\\");
            case '"' -> out.append("\\\"");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (c < 32 || c == 127) {
                    out.append(String.format(Locale.ROOT, "\\%03o", (int) c));
                } else {
                    out.append(c);
                }
            }
            }
        }
        return out.append('"').toString();
    }

    private void error(Element element, String message) {
        processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, element);
    }
}
