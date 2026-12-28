package me.blueslime.meteor.container.javac;

import com.sun.source.util.JavacTask;
import com.sun.source.util.Plugin;
import com.sun.source.util.TaskEvent;
import com.sun.source.util.TaskListener;
import com.sun.source.util.Trees;
import com.sun.tools.javac.api.BasicJavacTask;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.parser.ParserFactory;
import com.sun.tools.javac.tree.JCTree;
import com.sun.tools.javac.tree.JCTree.*;
import com.sun.tools.javac.tree.TreeScanner;
import me.blueslime.meteor.container.api.CompiledServicePlan;
import javax.tools.Diagnostic;
import java.util.*;

/**
 * Opt-in Java 25 compiler plugin. Generates a complete direct-access nestmate before javac ENTER.
 * unsupported declarations are left unmodified for APT/reflection. The emitted class requires only
 * container-api (never javac at runtime).
 */
public final class ContainerJavacPlugin implements Plugin {
    private static final String API = "me.blueslime.meteor.container.api.";
    private static final String DATA = "me.blueslime.meteor.implementation.data.";
    private static final String COMPANION = CompiledServicePlan.SUFFIX;

    @Override
    public String getName() {
        return "MeteorContainer";
    }

    @Override
    public void init(JavacTask task, String... args) {
        if (args.length != 0) {
            throw new IllegalArgumentException("MeteorContainer takes no arguments");
        }
        var parser = ParserFactory.instance(((BasicJavacTask) task).getContext());
        var trees = Trees.instance(task);
        task.addTaskListener(
            new TaskListener() {
                @Override
                public void finished(TaskEvent event) {
                    if (event.getKind() != TaskEvent.Kind.PARSE) {
                        return;
                    }
                    var unit = (JCCompilationUnit) event.getCompilationUnit();
                    for (var item : unit.defs) {
                        if (item instanceof JCClassDecl type && marked(type, unit)) {
                            try {
                                var plan = new Generator(unit, type).generate();
                                var generated = parser.newParser(plan, false, false, false)
                                    .parseCompilationUnit();
                                var wrapper = (JCClassDecl) generated.defs.getLast();
                                var nested = (JCClassDecl) wrapper.defs.getFirst();
                                // Adopt source position for normal javac
                                // attribution/diagnostics.
                                new TreeScanner() {
                                    @Override
                                    public void scan(JCTree node) {
                                        if (node != null) {
                                            node.pos = type.pos;
                                            super.scan(node);
                                        }
                                    }
                                }.scan(nested);
                                type.defs = type.defs.append(nested);
                            } catch (UnsupportedDeclaration unsupported) {
                                trees.printMessage(
                                    Diagnostic.Kind.NOTE,
                                    "MeteorContainer: using existing runtime/APT fallback: "
                                        + unsupported.getMessage(),
                                    type,
                                    unit
                                );
                            }
                        }
                    }
                }
            }
        );
    }

    private static boolean marked(JCClassDecl type, JCCompilationUnit unit) {
        return find(type.mods, API + "ServiceComponent", unit, false) != null;
    }

    /**
     * At PARSE, symbols are not yet attributed. Only unambiguous spelling is accepted: explicit
     * exact import, fully qualified spelling, or same package. Wildcards are deliberately not
     * guessed. A potential dependency annotation forces fallback.
     */
    private static JCAnnotation find(
        JCModifiers mods,
        String qualified,
        JCCompilationUnit unit,
        boolean strict
    ) {
        String simple = qualified.substring(qualified.lastIndexOf('.') + 1);
        for (var annotation : mods.annotations) {
            String text = annotation.annotationType.toString();
            if (text.equals(qualified)) {
                return annotation;
            }
            if (!text.equals(simple)) {
                continue;
            }
            if (unit.getPackageName() != null
                && (unit.getPackageName() + "." + simple).equals(qualified)) {
                return annotation;
            }
            for (var imp : unit.getImports()) {
                if (!imp.isStatic() && imp.getQualifiedIdentifier().toString().equals(qualified)) {
                    return annotation;
                }
            }
            if (strict) {
                throw unsupported("use explicit imports for @" + simple);
            }
        }
        return null;
    }

    private static UnsupportedDeclaration unsupported(String reason) {
        return new UnsupportedDeclaration(reason);
    }

    private static final class UnsupportedDeclaration extends RuntimeException {
        UnsupportedDeclaration(String message) {
            super(message, null, false, false);
        }
    }

    private record Key(
        String type,
        String identifier
    ) {}

    private record Field(
        JCVariableDecl field,
        Key key
    ) {}

    private record Method(
        JCMethodDecl method,
        List<Key> arguments,
        Key result
    ) {}

    private record Constructor(
        JCMethodDecl method,
        List<Key> arguments
    ) {}

    private static final class Generator {
        private final JCCompilationUnit unit;
        private final JCClassDecl owner;
        private final String name;
        private final String binary;
        private final List<Field> injectedFields = new ArrayList<>(),
            exportedFields = new ArrayList<>();
        private final List<Method> injectedMethods = new ArrayList<>(),
            exportedMethods = new ArrayList<>();
        private final List<JCMethodDecl> constructors = new ArrayList<>();
        private final Map<String, Integer> counts = new HashMap<>();
        private final LinkedHashMap<Key, String> keys = new LinkedHashMap<>();

        Generator(JCCompilationUnit unit, JCClassDecl owner) {
            this.unit = unit;
            this.owner = owner;
            name = owner.name.toString();
            binary = unit.getPackageName() == null ? name : unit.getPackageName() + "." + name;
        }

        String generate() {
            long flags = owner.mods.flags;
            if ((flags & Flags.PUBLIC) == 0
                || (flags
                    & (Flags.ABSTRACT
                        | Flags.INTERFACE
                        | Flags.ENUM
                        | Flags.RECORD
                        | Flags.ANNOTATION)) != 0
                || !owner.typarams.isEmpty()
                || owner.extending != null
                || !owner.implementing.isEmpty()
                || name.equals(COMPANION)) {
                throw unsupported(
                    "requires a public concrete non-generic top-level class without explicit inheritance"
                );
            }
            for (var decl : owner.defs) {
                if (decl instanceof JCClassDecl) {
                    throw unsupported("nested declarations are delegated to the standard plan");
                }
                if (decl instanceof JCMethodDecl method) {
                    if (method.name.contentEquals("<init>")) {
                        constructors.add(method);
                    } else {
                        counts.merge(method.name.toString(), 1, Integer::sum);
                    }
                }
            }
            if (constructors.size() > 1) {
                throw unsupported("constructor overloads");
            }
            Constructor ctor = constructor();
            for (var decl : owner.defs) {
                if (decl instanceof JCVariableDecl field) {
                    field(field);
                } else if (decl instanceof JCMethodDecl method
                    && !method.name.contentEquals("<init>")) {
                    method(method);
                }
            }
            if (injectedMethods.size() > 1 || exportedMethods.size() > 1) {
                throw unsupported("multiple annotated methods require reflective ordering");
            }
            injectedFields.sort(Comparator.comparing(f -> f.field().name.toString()));
            exportedFields.sort(Comparator.comparing(f -> f.field().name.toString()));
            ctor.arguments().forEach(this::key);
            injectedFields.forEach(f -> key(f.key()));
            injectedMethods.forEach(m -> m.arguments().forEach(this::key));
            exportedFields.forEach(f -> key(f.key()));
            exportedMethods.forEach(m -> key(m.result()));
            var out = new StringBuilder(
                "class __MeteorContainerWrapper { @java.lang.SuppressWarnings({\"unchecked\",\"rawtypes\"}) public static final class "
            )
                .append(COMPANION)
                .append(" implements ")
                .append(API)
                .append("CompiledServicePlan<")
                .append(name)
                .append("> {\n")
                .append("public ")
                .append(COMPANION)
                .append("() {}\n")
                .append("public java.lang.Class<")
                .append(name)
                .append("> type(){return ")
                .append(name)
                .append(".class;}\n")
                .append("public boolean supports(")
                .append(API)
                .append("CompiledServicePlan.Phase p){return p!=null;}\n");
            keys.forEach(
                (key, field) -> out.append("private static final ")
                    .append(API)
                    .append("ServiceKey<?> ")
                    .append(field)
                    .append("=")
                    .append(API)
                    .append("ServiceKey.of(")
                    .append(key.type())
                    .append(".class,")
                    .append(literal(key.identifier()))
                    .append(");\n")
            );
            validateExportKeys(out);
            construct(out, ctor);
            inject(out);
            export(out);
            return out.append("}}").toString();
        }

        private Constructor constructor() {
            if (constructors.isEmpty()) {
                return new Constructor(null, List.of());
            }
            var ctor = constructors.getFirst();
            var marker = find(ctor.mods, DATA + "Implement", unit, true);
            if (marker == null
                && !ctor.params.isEmpty()
                && ctor.params.stream()
                    .anyMatch(p -> find(p.mods, DATA + "Implement", unit, true) == null)) {
                throw unsupported("no unambiguous injectable constructor");
            }
            return new Constructor(ctor, parameters(ctor, marker));
        }

        private void field(JCVariableDecl field) {
            var inject = find(field.mods, DATA + "Implement", unit, true);
            var export = find(field.mods, DATA + "Register", unit, true);
            if (inject != null) {
                if ((field.mods.flags & (Flags.FINAL | Flags.STATIC)) != 0) {
                    throw unsupported("invalid injected field " + field.name);
                }
                injectedFields.add(
                    new Field(field, new Key(simpleType(field.vartype), identifier(inject)))
                );
            }
            if (export != null) {
                var key = new Key(simpleType(field.vartype), identifier(export));
                exportedFields.add(new Field(field, key));
            }
        }

        private void method(JCMethodDecl method) {
            var inject = find(method.mods, DATA + "Implement", unit, true);
            var export = find(method.mods, DATA + "Register", unit, true);
            if (inject == null && export == null) {
                return;
            }
            if (counts.get(method.name.toString()) != 1 || !method.typarams.isEmpty()) {
                throw unsupported("generic or overloaded annotated method " + method.name);
            }
            if (inject != null) {
                if ((method.mods.flags & Flags.STATIC) != 0
                    || !method.restype.toString().equals("void")) {
                    throw unsupported("invalid injected method " + method.name);
                }
                injectedMethods.add(new Method(method, parameters(method, inject), null));
            }
            if (export != null) {
                if (!method.params.isEmpty()) {
                    throw unsupported("export method must have no arguments");
                }
                var key = new Key(simpleType(method.restype), identifier(export));
                exportedMethods.add(new Method(method, List.of(), key));
            }
        }

        private List<Key> parameters(JCMethodDecl method, JCAnnotation marker) {
            if (!method.typarams.isEmpty() || (method.mods.flags & Flags.VARARGS) != 0) {
                throw unsupported("generic or varargs executable");
            }
            String defaultId = identifier(marker);
            if (!defaultId.isEmpty() && method.params.size() != 1) {
                throw unsupported("method identifier requires one parameter");
            }
            var result = new ArrayList<Key>();
            for (var parameter : method.params) {
                if ((parameter.mods.flags & Flags.VARARGS) != 0) {
                    throw unsupported("varargs executable");
                }
                var own = find(parameter.mods, DATA + "Implement", unit, true);
                result.add(
                    new Key(
                        simpleType(parameter.vartype),
                        own == null ? defaultId : identifier(own)
                    )
                );
            }
            return List.copyOf(result);
        }

        private String key(Key key) {
            return keys.computeIfAbsent(key, k -> "_key" + keys.size());
        }

        private static String simpleType(JCTree type) {
            if (type instanceof JCArrayTypeTree array) {
                return simpleType(array.elemtype) + "[]";
            }
            if (type instanceof JCPrimitiveTypeTree primitive) {
                String text = primitive.toString();
                if (text.equals("void")) {
                    throw unsupported("void service type");
                }
                return text;
            }
            if (type instanceof JCIdent || type instanceof JCFieldAccess) {
                String text = type.toString();
                if (!text.matches(
                    "[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*(\\.[\\p{javaJavaIdentifierStart}][\\p{javaJavaIdentifierPart}]*)*"
                )
                    || text.equals("Void")
                    || text.equals("java.lang.Void")) {
                    throw unsupported("non-reifiable service type " + text);
                }
                return text;
            }
            throw unsupported("generic/type-annotated/non-reifiable service type " + type);
        }

        private static String identifier(JCAnnotation annotation) {
            if (annotation == null || annotation.args.isEmpty()) {
                return "";
            }
            if (annotation.args.size() == 1
                && annotation.args.getFirst() instanceof JCAssign assignment
                && assignment.lhs.toString().equals("identifier")
                && assignment.rhs instanceof JCLiteral literal
                && literal.getValue() instanceof String value) {
                return value;
            }
            throw unsupported("identifier must be a string literal in javac mode");
        }

        private String resolve(StringBuilder out, List<Key> arguments, String prefix) {
            var args = new ArrayList<String>();
            int i = 0;
            for (var arg : arguments) {
                String local = prefix + i++;
                out.append("java.lang.Object ")
                    .append(local)
                    .append("=resolver.require(")
                    .append(key(arg))
                    .append(");\n");
                args.add("(" + arg.type() + ")" + local);
            }
            return String.join(",", args);
        }

        private void validateExportKeys(StringBuilder out) {
            var exported = new ArrayList<String>();
            exportedFields.forEach(f -> exported.add(key(f.key())));
            exportedMethods.forEach(m -> exported.add(key(m.result())));
            out.append("private static boolean _unique(")
                .append(API)
                .append(
                    "ServiceKey<?>... values){return new java.util.HashSet<>(java.util.Arrays.asList(values)).size()==values.length;}\n"
                )
                .append("private static final boolean _validExports=_unique(")
                .append(String.join(",", exported))
                .append(");\n")
                .append("private static void _validateExports(){if(!_validExports)throw new ")
                .append(API)
                .append("ServiceResolutionException(")
                .append(literal("Duplicate @Register binding in " + binary))
                .append("); }\n");
        }

        private void construct(StringBuilder out, Constructor constructor) {
            out.append("public ")
                .append(name)
                .append(" construct(")
                .append(API)
                .append("ServiceResolver resolver){\n");
            String args = resolve(out, constructor.arguments(), "_a");
            out.append("try{return new ").append(name).append("(").append(args).append(");}");
            wrapped(out, "Cannot construct " + binary);
            out.append("}\n");
        }

        private void inject(StringBuilder out) {
            out.append("public void inject(")
                .append(name)
                .append(" instance,")
                .append(API)
                .append("ServiceResolver resolver){_validateExports();\n");
            int i = 0;
            for (var field : injectedFields) {
                String arg = resolve(out, List.of(field.key()), "_a" + i++ + "_");
                out.append("try{instance.")
                    .append(field.field().name)
                    .append("=")
                    .append(arg)
                    .append(";}");
                wrapped(out, "Cannot inject " + binary);
            }
            for (var method : injectedMethods) {
                String args = resolve(out, method.arguments(), "_a" + i++ + "_");
                out.append("try{instance.")
                    .append(method.method().name)
                    .append("(")
                    .append(args)
                    .append(");}");
                wrapped(out, "Cannot inject " + binary);
            }
            out.append("}\n");
        }

        private void export(StringBuilder out) {
            out.append("private static <U> ")
                .append(API)
                .append("ServiceBinding<U> _binding(")
                .append(API)
                .append("ServiceKey<U> key,java.lang.Object value,")
                .append(API)
                .append("RegistrationOptions options){return new ")
                .append(API)
                .append("ServiceBinding<>(key,key.cast(value),options);}\n")
                .append("public java.util.List<")
                .append(API)
                .append("ServiceBinding<?>> exports(")
                .append(name)
                .append(" instance,")
                .append(API)
                .append(
                    "RegistrationOptions options){_validateExports();var bindings=new java.util.ArrayList<"
                )
                .append(API)
                .append("ServiceBinding<?>>();\n");
            int i = 0;
            for (var field : exportedFields) {
                String v = "_v" + i++;
                out.append("java.lang.Object ")
                    .append(v)
                    .append("=")
                    .append((field.field().mods.flags & Flags.STATIC) != 0 ? name : "instance")
                    .append(".")
                    .append(field.field().name)
                    .append(";if(")
                    .append(v)
                    .append("!=null)bindings.add(_binding(")
                    .append(key(field.key()))
                    .append(",")
                    .append(v)
                    .append(",options));\n");
            }
            for (var method : exportedMethods) {
                String v = "_v" + i++;
                out.append("java.lang.Object ")
                    .append(v)
                    .append(";try{")
                    .append(v)
                    .append("=")
                    .append(
                        (method.method().mods.flags & Flags.STATIC) != 0
                            ? name
                            : "instance"
                    )
                    .append(".")
                    .append(method.method().name)
                    .append("();}");
                wrapped(out, "Cannot export bindings from " + binary);
                out.append("if(")
                    .append(v)
                    .append("==null)throw new ")
                    .append(API)
                    .append("ServiceResolutionException(")
                    .append(
                        literal(
                            "@Register returned null: "
                                + binary
                                + "."
                                + method.method().name
                        )
                    )
                    .append(");bindings.add(_binding(")
                    .append(key(method.result()))
                    .append(",")
                    .append(v)
                    .append(",options));\n");
            }
            out.append("return java.util.List.copyOf(bindings);}\n");
        }

        private static void wrapped(StringBuilder out, String description) {
            out.append(
                "catch(java.lang.Error error){throw error;}catch(java.lang.Throwable failure){throw new "
            )
                .append(API)
                .append("ServiceResolutionException(")
                .append(literal(description))
                .append(",failure);}\n");
        }
    }

    private static String literal(String value) {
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
}
