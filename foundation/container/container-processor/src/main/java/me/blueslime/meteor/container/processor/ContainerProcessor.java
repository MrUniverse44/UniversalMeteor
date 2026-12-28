package me.blueslime.meteor.container.processor;

import me.blueslime.meteor.container.api.CompiledServicePlan;
import me.blueslime.meteor.container.api.ServiceComponent;
import me.blueslime.meteor.container.processor.model.MemberRules;
import me.blueslime.meteor.implementation.data.Implement;
import me.blueslime.meteor.implementation.data.Register;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.lang.model.util.*;
import javax.tools.Diagnostic;
import java.io.IOException;
import java.util.*;

/**
 * Isolating per-type companion generation plus a local compilation graph check. Generated
 * operations call ordinary Java. No AST mutation or processor dependency at runtime.
 */
@SupportedAnnotationTypes(
    {
        "me.blueslime.meteor.implementation.data.Implement",
        "me.blueslime.meteor.implementation.data.Register",
        "me.blueslime.meteor.container.api.ServiceComponent"
    }
)
@SupportedSourceVersion(SourceVersion.RELEASE_25)
@SupportedOptions("meteor.container.strictCycles")
public final class ContainerProcessor extends AbstractProcessor {
    private static final String API = "me.blueslime.meteor.container.api.";

    private record Key(
        TypeMirror type,
        String id
    ) {}

    private record Candidate(
        TypeElement type,
        List<Key> requirements
    ) {}

    private final Map<String, Candidate> graph = new TreeMap<>();
    private final Set<String> seen = new HashSet<>();
    private Types types;
    private Elements elements;
    private boolean invalid;

    @Override
    public synchronized void init(ProcessingEnvironment env) {
        super.init(env);
        types = env.getTypeUtils();
        elements = env.getElementUtils();
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        if (round.processingOver()) {
            if (!round.errorRaised()) {
                validateCycles();
            }
            return false;
        }
        var owners = new TreeMap<String, TypeElement>();
        for (var annotation : List.of(Implement.class, Register.class, ServiceComponent.class)) {
            for (var member : round.getElementsAnnotatedWith(annotation)) {
                Element owner = member;
                while (owner != null && !(owner instanceof TypeElement)) {
                    owner = owner.getEnclosingElement();
                }
                if (owner instanceof TypeElement type) {
                    owners.put(binary(type), type);
                }
            }
        }
        for (var type : owners.values()) {
            if (seen.add(binary(type))) {
                processType(type);
            }
        }
        return false;
    }

    private String binary(TypeElement type) {
        return elements.getBinaryName(type).toString();
    }

    private void processType(TypeElement type) {
        invalid = false;
        var fields = ElementFilter.fieldsIn(type.getEnclosedElements()).stream()
            .sorted(Comparator.comparing(f -> f.getSimpleName().toString()))
            .toList();
        var methods = ElementFilter.methodsIn(type.getEnclosedElements()).stream()
            .sorted(Comparator.comparing(this::methodOrder))
            .toList();
        var constructors = ElementFilter.constructorsIn(type.getEnclosedElements());
        boolean explicitComponent = type.getAnnotation(ServiceComponent.class) != null;

        var explicit = constructors.stream()
            .filter(c -> c.getAnnotation(Implement.class) != null)
            .toList();
        var parameterAnnotated = constructors.stream()
            .filter(
                c -> !c.getParameters().isEmpty()
                    && c.getParameters().stream()
                        .allMatch(
                            p -> p.getAnnotation(
                                Implement.class
                            ) != null
                        )
            )
            .toList();
        check(type, MemberRules.constructorAmbiguity(explicit.size(), parameterAnnotated.size()));
        for (var ctor : explicit) {
            check(
                ctor,
                MemberRules.identifierArity(
                    ctor.getAnnotation(Implement.class).identifier(),
                    ctor.getParameters().size()
                )
            );
        }
        ExecutableElement ctor = !explicit.isEmpty()
            ? explicit.getFirst()
            : !parameterAnnotated.isEmpty()
                ? parameterAnnotated.getFirst()
                : constructors.stream()
                    .filter(c -> c.getParameters().isEmpty())
                    .findFirst()
                    .orElse(null);

        boolean concrete = (type.getKind() == ElementKind.CLASS || type.getKind() == ElementKind.RECORD)
            && !type.getModifiers().contains(Modifier.ABSTRACT);
        if (explicitComponent && !concrete) {
            error(type, "@ServiceComponent requires a concrete class or record");
        }
        if (explicitComponent && ctor == null && concrete) {
            error(
                type,
                "No injectable constructor; provide a no-argument or @Implement constructor"
            );
        }

        var requirements = new ArrayList<Key>();
        if (ctor != null) {
            requirements.addAll(parameters(ctor));
        }
        var exports = new HashSet<String>();
        for (var field : fields) {
            var inject = field.getAnnotation(Implement.class);
            var register = field.getAnnotation(Register.class);
            if (inject != null) {
                check(
                    field,
                    MemberRules.injectedField(
                        has(field, Modifier.STATIC),
                        has(field, Modifier.FINAL)
                    )
                );
                check(field, MemberRules.serviceType(invalidType(field.asType())));
                requirements.add(new Key(field.asType(), inject.identifier()));
            }
            if (register != null) {
                check(field, MemberRules.serviceType(invalidType(field.asType())));
                unique(field, exports, new Key(field.asType(), register.identifier()));
            }
        }
        for (var method : methods) {
            var inject = method.getAnnotation(Implement.class);
            var register = method.getAnnotation(Register.class);
            if (inject != null) {
                check(
                    method,
                    MemberRules.injectedMethod(
                        has(method, Modifier.STATIC),
                        method.getReturnType().getKind() == TypeKind.VOID
                    )
                );
                check(
                    method,
                    MemberRules.identifierArity(
                        inject.identifier(),
                        method.getParameters().size()
                    )
                );
                requirements.addAll(parameters(method));
            }
            if (register != null) {
                check(
                    method,
                    MemberRules.registeredMethod(
                        invalidType(method.getReturnType()),
                        method.getParameters().size()
                    )
                );
                unique(method, exports, new Key(method.getReturnType(), register.identifier()));
            }
        }
        if (invalid || !concrete) {
            return;
        }
        graph.put(binary(type), new Candidate(type, List.copyOf(requirements)));

        // A private/inaccessible/generic owner or non-static inner class needs the normal runtime.
        if (!accessibleType(type.asType(), pkg(type))
            || !type.getTypeParameters().isEmpty()
            || type.getNestingKind() == NestingKind.LOCAL
            || type.getNestingKind() == NestingKind.ANONYMOUS
            || type.getNestingKind() == NestingKind.MEMBER && !has(type, Modifier.STATIC)) {
            if (explicitComponent) {
                note(
                    type,
                    "Using runtime fallback for inaccessible, generic or non-static inner owner"
                );
            }
            return;
        }

        var injectedFields = fields.stream().filter(f -> f.getAnnotation(Implement.class) != null).toList();
        var injectedMethods = methods.stream().filter(m -> m.getAnnotation(Implement.class) != null).toList();
        var exportedFields = fields.stream().filter(f -> f.getAnnotation(Register.class) != null).toList();
        var exportedMethods = methods.stream().filter(m -> m.getAnnotation(Register.class) != null).toList();
        // Preserve reflection ordering/inheritance exactly for inherited annotations and overloaded
        // injection methods. No accidental double calls to overridden superclass declarations.
        boolean inherited = hasAnnotatedSuperclass(type);
        boolean overloaded = injectedMethods.stream()
            .anyMatch(
                m -> methods.stream()
                    .filter(
                        n -> n.getSimpleName()
                            .contentEquals(
                                m
                                    .getSimpleName()
                            )
                    )
                    .count() != 1
            );
        boolean construct = ctor != null
            && !has(ctor, Modifier.PRIVATE)
            && constructors.size() == 1 // overload resolution can differ for generics/varargs
            && parametersAccessible(ctor, type);
        // Explicit overload selection is safe if all other overloads differ in arity and none is
        // varargs.
        if (ctor != null
            && !has(ctor, Modifier.PRIVATE)
            && parametersAccessible(ctor, type)
            && constructors.stream()
                .filter(c -> c != ctor)
                .noneMatch(
                    c -> c.isVarArgs()
                        || c.getParameters().size() == ctor.getParameters().size()
                )
            && !ctor.isVarArgs()) {
            construct = true;
        }
        boolean inject = !inherited
            && !overloaded
            && injectedFields.stream()
                .allMatch(
                    f -> !has(f, Modifier.PRIVATE)
                        && accessibleType(f.asType(), pkg(type))
                )
            && injectedMethods.stream()
                .allMatch(
                    m -> !has(m, Modifier.PRIVATE)
                        && parametersAccessible(m, type)
                );
        boolean export = !inherited
            && exportedFields.stream()
                .allMatch(
                    f -> !has(f, Modifier.PRIVATE)
                        && accessibleType(f.asType(), pkg(type))
                )
            && exportedMethods.stream()
                .allMatch(
                    m -> !has(m, Modifier.PRIVATE)
                        && accessibleType(
                            m.getReturnType(),
                            pkg(type)
                        )
                        && methods.stream()
                            .filter(
                                n -> n.getSimpleName()
                                    .contentEquals(
                                        m
                                            .getSimpleName()
                                    )
                            )
                            .count() == 1
                );
        try {
            generate(
                type,
                ctor,
                injectedFields,
                injectedMethods,
                exportedFields,
                exportedMethods,
                construct,
                inject,
                export
            );
        } catch (IOException ex) {
            error(type, "Cannot generate service plan: " + ex.getMessage());
        }
    }

    private List<Key> parameters(ExecutableElement executable) {
        var annotation = executable.getAnnotation(Implement.class);
        String defaultId = annotation == null ? "" : annotation.identifier();
        var keys = new ArrayList<Key>();
        for (var parameter : executable.getParameters()) {
            check(parameter, MemberRules.serviceType(invalidType(parameter.asType())));
            var own = parameter.getAnnotation(Implement.class);
            keys.add(new Key(parameter.asType(), own == null ? defaultId : own.identifier()));
        }
        return keys;
    }

    private boolean invalidType(TypeMirror mirror) {
        return mirror.getKind() == TypeKind.VOID
            || types.erasure(mirror).toString().equals("java.lang.Void");
    }

    private void unique(Element element, Set<String> exports, Key key) {
        String identity = types.erasure(key.type()) + "\0" + key.id();
        if (!exports.add(identity)) {
            error(
                element,
                "Duplicate @Register binding: "
                    + types.erasure(key.type())
                    + " ["
                    + key.id()
                    + "]"
            );
        }
    }

    private String methodOrder(ExecutableElement m) {
        // Existing reflective ordering is Method.toGenericString(). With more than one
        // injected or exported method, defer ordering to reflection (see generation).
        return m.getSimpleName() + m.getParameters().toString();
    }

    private boolean has(Element e, Modifier m) {
        return e.getModifiers().contains(m);
    }

    private String pkg(TypeElement t) {
        return elements.getPackageOf(t).getQualifiedName().toString();
    }

    private boolean accessibleType(TypeMirror mirror, String targetPackage) {
        var erased = types.erasure(mirror);
        return switch (erased.getKind()) {
        case BOOLEAN, BYTE, SHORT, INT, LONG, CHAR, FLOAT, DOUBLE -> true;
        case ARRAY -> accessibleType(((ArrayType) erased).getComponentType(), targetPackage);
        case DECLARED -> {
            Element owner = ((DeclaredType) erased).asElement();
            boolean accessible = true;
            while (owner instanceof TypeElement type) {
                if (has(type, Modifier.PRIVATE)
                    || !has(type, Modifier.PUBLIC) && !pkg(type).equals(targetPackage)) {
                    accessible = false;
                    break;
                }
                owner = type.getEnclosingElement();
            }
            yield accessible;
        }
        default -> false;
        };
    }

    private boolean parametersAccessible(ExecutableElement exec, TypeElement type) {
        // Non-reifiable method type variables or generic overloads are delegated to reflection.
        return exec.getTypeParameters().isEmpty()
            && exec.getParameters().stream()
                .allMatch(
                    p -> accessibleType(p.asType(), pkg(type))
                        && p.asType().getKind() != TypeKind.TYPEVAR
                );
    }

    private boolean hasAnnotatedSuperclass(TypeElement type) {
        TypeMirror parent = type.getSuperclass();
        while (parent.getKind() == TypeKind.DECLARED) {
            var superclass = (TypeElement) ((DeclaredType) parent).asElement();
            if (superclass.getQualifiedName().contentEquals("java.lang.Object")) {
                return false;
            }
            if (superclass.getEnclosedElements().stream()
                .anyMatch(
                    e -> e.getAnnotation(Implement.class) != null
                        || e.getAnnotation(Register.class) != null
                )) {
                return true;
            }
            parent = superclass.getSuperclass();
        }
        return parent.getKind() == TypeKind.ERROR;
    }

    private void generate(
        TypeElement type,
        ExecutableElement ctor,
        List<VariableElement> injectFields,
        List<ExecutableElement> injectMethods,
        List<VariableElement> exportFields,
        List<ExecutableElement> exportMethods,
        boolean construct,
        boolean inject,
        boolean export
    )
        throws IOException {
        // Keep the same reflective member ordering even when modifier/return-type ordering differs.
        if (injectMethods.size() > 1) {
            inject = false;
        }
        if (exportMethods.size() > 1) {
            export = false;
        }
        String packageName = pkg(type);
        String qualified = type.getQualifiedName().toString();
        String simple = binary(type).substring(packageName.isEmpty() ? 0 : packageName.length() + 1)
            + CompiledServicePlan.SUFFIX;
        String full = packageName.isEmpty() ? simple : packageName + "." + simple;
        var out = new StringBuilder();
        if (!packageName.isEmpty()) {
            out.append("package ").append(packageName).append(";\n");
        }
        out.append("@SuppressWarnings({\"unchecked\",\"rawtypes\"})\npublic final class ")
            .append(simple)
            .append(" implements ")
            .append(API)
            .append("CompiledServicePlan<")
            .append(qualified)
            .append("> {\n")
            .append("public ")
            .append(simple)
            .append("() {}\n")
            .append("public Class<")
            .append(qualified)
            .append("> type() { return ")
            .append(qualified)
            .append(".class; }\n")
            .append("public boolean supports(Phase p) { return switch(p) { case CONSTRUCT -> ")
            .append(construct)
            .append("; case INJECT -> ")
            .append(inject)
            .append("; case EXPORT -> ")
            .append(export)
            .append("; }; }\n");
        if (construct) {
            out.append("public ")
                .append(qualified)
                .append(" construct(")
                .append(API)
                .append("ServiceResolver resolver) {\n");
            var args = resolve(out, parameters(ctor), "a");
            out.append("try { return new ")
                .append(qualified)
                .append("(")
                .append(args)
                .append("); }");
            wrapped(out, "Cannot construct " + binary(type));
            out.append("}\n");
        }
        if (inject) {
            out.append("public void inject(")
                .append(qualified)
                .append(" instance, ")
                .append(API)
                .append("ServiceResolver resolver) {\n");
            int step = 0;
            for (var field : injectFields) {
                Key key = new Key(field.asType(), field.getAnnotation(Implement.class).identifier());
                String args = resolve(out, List.of(key), "a" + step++ + "_");
                out.append("try { instance.")
                    .append(field.getSimpleName())
                    .append(" = ")
                    .append(args)
                    .append("; }");
                wrapped(out, "Cannot inject " + binary(type));
            }
            for (var method : injectMethods) {
                String args = resolve(out, parameters(method), "a" + step++ + "_");
                out.append("try { instance.")
                    .append(method.getSimpleName())
                    .append("(")
                    .append(args)
                    .append("); }");
                wrapped(out, "Cannot inject " + binary(type));
            }
            out.append("}\n");
        }
        if (export) {
            out.append("public java.util.List<")
                .append(API)
                .append("ServiceBinding<?>> exports(")
                .append(qualified)
                .append(" instance, ")
                .append(API)
                .append("RegistrationOptions options) {\n")
                .append("var bindings = new java.util.ArrayList<")
                .append(API)
                .append("ServiceBinding<?>>();\n");
            int step = 0;
            for (var field : exportFields) {
                Key key = new Key(field.asType(), field.getAnnotation(Register.class).identifier());
                String var = "value" + step++;
                out.append("Object ")
                    .append(var)
                    .append(" = ")
                    .append(has(field, Modifier.STATIC) ? qualified : "instance")
                    .append(".")
                    .append(field.getSimpleName())
                    .append(";\nif (")
                    .append(var)
                    .append(" != null) ");
                appendBinding(out, key, var);
            }
            for (var method : exportMethods) {
                Key key = new Key(
                    method.getReturnType(),
                    method.getAnnotation(Register.class).identifier()
                );
                String var = "value" + step++;
                out.append("Object ")
                    .append(var)
                    .append(";\ntry { ")
                    .append(var)
                    .append(" = ")
                    .append(has(method, Modifier.STATIC) ? qualified : "instance")
                    .append(".")
                    .append(method.getSimpleName())
                    .append("(); }");
                wrapped(out, "Cannot export bindings from " + binary(type));
                out.append("if (")
                    .append(var)
                    .append(" == null) throw new ")
                    .append(API)
                    .append("ServiceResolutionException(")
                    .append(
                        literal(
                            "@Register returned null: "
                                + binary(type)
                                + "."
                                + method.getSimpleName()
                        )
                    )
                    .append(");\n");
                appendBinding(out, key, var);
            }
            out.append("return java.util.List.copyOf(bindings);\n}\n");
        }
        out.append("}\n");
        try (var writer = processingEnv.getFiler().createSourceFile(full, type).openWriter()) {
            writer.write(out.toString());
        }
    }

    private String resolve(StringBuilder out, List<Key> values, String prefix) {
        var args = new ArrayList<String>();
        for (int i = 0; i < values.size(); i++) {
            Key key = values.get(i);
            String name = prefix + i;
            out.append("var ")
                .append(name)
                .append(" = resolver.require(")
                .append(keyExpression(key))
                .append(");\n");
            args.add("(" + types.erasure(key.type()) + ") " + name);
        }
        return String.join(", ", args);
    }

    private String keyExpression(Key key) {
        return API
            + "ServiceKey.of("
            + types.erasure(key.type())
            + ".class, "
            + literal(key.id())
            + ")";
    }

    private void appendBinding(StringBuilder out, Key key, String value) {
        String expr = keyExpression(key);
        // Explicit Class-key cast handles primitive boxing and erased generic contracts alike.
        out.append("bindings.add(new ")
            .append(API)
            .append("ServiceBinding<>(")
            .append(expr)
            .append(", ")
            .append(expr)
            .append(".cast(")
            .append(value)
            .append("), options));\n");
    }

    private static void wrapped(StringBuilder out, String description) {
        out.append(" catch (Error error) { throw error; } catch (Throwable failure) { throw new ")
            .append(API)
            .append("ServiceResolutionException(")
            .append(literal(description))
            .append(", failure); }\n");
    }

    static String literal(String value) {
        var out = new StringBuilder("\"");
        for (char ch : value.toCharArray()) {
            switch (ch) {
            case '\\' -> out.append("\\\\");
            case '"' -> out.append("\\\"");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (ch < 32 || ch == 127) {
                    out.append(String.format("\\%03o", (int) ch));
                } else {
                    out.append(ch);
                }
            }
            }
        }
        return out.append('"').toString();
    }

    private void validateCycles() {
        boolean strict = Boolean.parseBoolean(
            processingEnv.getOptions().get("meteor.container.strictCycles")
        );
        var marks = new HashMap<String, Integer>();
        var path = new ArrayList<String>();
        var emitted = new HashSet<String>();
        for (var root : graph.keySet()) {
            visit(root, marks, path, emitted, strict);
        }
    }

    private void visit(
        String name,
        Map<String, Integer> marks,
        List<String> path,
        Set<String> emitted,
        boolean strict
    ) {
        if (marks.getOrDefault(name, 0) == 2) {
            return;
        }
        if (marks.getOrDefault(name, 0) == 1) {
            var chain = new ArrayList<>(path.subList(path.indexOf(name), path.size()));
            chain.add(name);
            String message = "Potential circular local injection (pre-registered services may break it): "
                + chain;
            if (emitted.add(message)) {
                processingEnv
                    .getMessager()
                    .printMessage(
                        strict ? Diagnostic.Kind.ERROR : Diagnostic.Kind.WARNING,
                        message,
                        graph.get(name).type()
                    );
            }
            return;
        }
        marks.put(name, 1);
        path.add(name);
        for (var dependency : graph.get(name).requirements()) {
            if (!dependency.id().isEmpty()) {
                continue;
            }
            var erased = types.erasure(dependency.type());
            if (erased.getKind() != TypeKind.DECLARED) {
                continue;
            }
            String target = binary((TypeElement) ((DeclaredType) erased).asElement());
            if (graph.containsKey(target)) {
                visit(target, marks, path, emitted, strict);
            }
        }
        path.removeLast();
        marks.put(name, 2);
    }

    private void check(Element e, String message) {
        if (message != null) {
            error(e, message);
        }
    }

    private void error(Element e, String message) {
        invalid = true;
        processingEnv.getMessager().printMessage(Diagnostic.Kind.ERROR, message, e);
    }

    private void note(Element e, String message) {
        processingEnv.getMessager().printMessage(Diagnostic.Kind.NOTE, message, e);
    }
}
