package me.blueslime.meteor.storage.javac;

import com.sun.source.util.JavacTask;
import com.sun.source.util.Plugin;
import com.sun.source.util.TaskEvent;
import com.sun.source.util.TaskListener;
import com.sun.source.util.Trees;
import com.sun.tools.javac.api.BasicJavacTask;
import com.sun.tools.javac.code.Flags;
import com.sun.tools.javac.code.TypeTag;
import com.sun.tools.javac.tree.JCTree;
import com.sun.tools.javac.tree.JCTree.*;
import com.sun.tools.javac.tree.TreeCopier;
import com.sun.tools.javac.tree.TreeMaker;
import com.sun.tools.javac.util.List;
import com.sun.tools.javac.util.ListBuffer;
import com.sun.tools.javac.util.Name;
import com.sun.tools.javac.util.Names;
import me.blueslime.meteor.storage.javac.model.StorageGeneration.Field;
import me.blueslime.meteor.storage.javac.model.StorageGeneration.Options;

import javax.tools.Diagnostic;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** Explicit compile-time tool. Adds members before ENTER. No runtime compiler dependency. */
public final class StorageJavacPlugin implements Plugin {
    private static final String PACKAGE = "me.blueslime.meteor.storage.interfaces.";

    @Override
    public String getName() {
        return "MeteorStorage";
    }

    @Override
    public void init(JavacTask task, String... args) {
        var context = ((BasicJavacTask) task).getContext();
        var maker = TreeMaker.instance(context);
        var names = Names.instance(context);
        var trees = Trees.instance(task);
        task.addTaskListener(
            new TaskListener() {
                @Override
                public void finished(TaskEvent event) {
                    if (event.getKind() != TaskEvent.Kind.PARSE) {
                        return;
                    }
                    var unit = (JCCompilationUnit) event.getCompilationUnit();
                    for (JCTree item : unit.defs) {
                        if (!(item instanceof JCClassDecl type)
                            || (type.mods.flags
                                & (Flags.INTERFACE
                                    | Flags.ENUM
                                    | Flags.RECORD
                                    | Flags.ABSTRACT)) != 0) {
                            continue;
                        }
                        var marker = annotation(type.mods, "StorageEntity", unit);
                        if (marker == null) {
                            continue;
                        }
                        var g = new Generator(unit, type, maker, names, trees);
                        g.generate(marker);
                    }
                }
            }
        );
    }

    private static JCAnnotation annotation(
        JCModifiers modifiers,
        String simple,
        JCCompilationUnit unit
    ) {
        String qualified = PACKAGE + simple;
        for (JCAnnotation a : modifiers.annotations) {
            String text = a.annotationType.toString();
            if (text.equals(qualified)) {
                return a;
            }
            if (!text.equals(simple)) {
                continue;
            }
            if (unit.getPackageName() != null
                && (unit.getPackageName().toString() + ".").equals(PACKAGE)) {
                return a;
            }
            boolean wildcard = false, conflict = false;
            for (var i : unit.getImports()) {
                if (i.isStatic()) {
                    continue;
                }
                String imported = i.getQualifiedIdentifier().toString();
                if (imported.equals(qualified)) {
                    return a;
                }
                if (imported.endsWith("." + simple)) {
                    conflict = true;
                }
                if (imported.equals(PACKAGE + "*")) {
                    wildcard = true;
                }
            }
            // The opt-in marker must be explicit. Field/constructor annotations may use the domain
            // wildcard.
            if (!simple.equals("StorageEntity") && wildcard && !conflict) {
                return a;
            }
        }
        return null;
    }

    private record Member(
        JCVariableDecl tree,
        Field shape
    ) {}

    private record BuilderDefault(
        JCExpression expression,
        boolean required
    ) {}

    private static final class Generator {
        private final JCCompilationUnit unit;
        private final JCClassDecl type;
        private final TreeMaker maker;
        private final Names names;
        private final Trees trees;
        private final TreeCopier<Void> copier;
        private final java.util.List<Member> fields = new ArrayList<>();
        private final java.util.List<JCMethodDecl> constructors = new ArrayList<>();
        private final Set<String> signatures = new HashSet<>();
        private final ListBuffer<JCTree> additions = new ListBuffer<>();

        Generator(
            JCCompilationUnit unit,
            JCClassDecl type,
            TreeMaker maker,
            Names names,
            Trees trees
        ) {
            this.unit = unit;
            this.type = type;
            this.maker = maker;
            this.names = names;
            this.trees = trees;
            copier = new TreeCopier<>(maker);
            for (JCTree decl : type.defs) {
                if (decl instanceof JCVariableDecl f) {
                    var shape = new Field(
                        f.name.toString(),
                        f.vartype.toString().equals("boolean"),
                        (f.mods.flags & Flags.STATIC) != 0,
                        (f.mods.flags & Flags.FINAL) != 0,
                        f.init != null,
                        annotation(f.mods, "StorageIgnore", unit) != null
                            || (f.mods.flags & Flags.TRANSIENT) != 0,
                        annotation(f.mods, "StorageIdentifier", unit) != null
                    );
                    fields.add(new Member(f, shape));
                } else if (decl instanceof JCMethodDecl m) {
                    if (m.name.equals(names.init)) {
                        constructors.add(m);
                    } else {
                        signatures.add(m.name + "/" + m.params.size());
                    }
                }
            }
        }

        private void error(JCTree node, String message) {
            trees.printMessage(Diagnostic.Kind.ERROR, "MeteorStorage: " + message, node, unit);
        }

        private Options options(JCAnnotation marker) {
            var options = Options.defaults();
            for (JCExpression arg : marker.args) {
                if (!(arg instanceof JCAssign assignment)
                    || !(assignment.rhs instanceof JCLiteral literal)
                    || !(literal.getValue() instanceof Boolean value)) {
                    error(arg, "@StorageEntity options must be boolean literals");
                    continue;
                }
                options = options.with(assignment.lhs.toString(), value);
            }
            return options;
        }

        void generate(JCAnnotation marker) {
            Options options = options(marker);
            for (Member member : fields) {
                accessors(member, options);
            }
            var persistent = fields.stream().filter(f -> f.shape.persistent()).toList();

            boolean fullAvailable = false;
            if (options.autoConstructor() || options.builder()) {
                if (persistent.stream()
                    .anyMatch(f -> f.shape.finalField() && f.shape.initialized())) {
                    error(
                        type,
                        "initialized final persistent fields require a manual hydration strategy; autoConstructor/builder cannot assign them"
                    );
                } else if (fields.stream()
                    .anyMatch(f -> f.shape.ignored() && f.shape.blankFinal())) {
                    error(
                        type,
                        "ignored blank-final field cannot be initialized by an automatic persistent constructor"
                    );
                } else {
                    var matching = constructors.stream().filter(c -> matches(c, persistent)).findFirst();
                    if (matching.isPresent()) {
                        fullAvailable = true;
                        if (options.builder()
                            && !matching.get().params.stream()
                                .map(p -> p.name.toString())
                                .toList()
                                .equals(
                                    persistent.stream()
                                        .map(f -> f.shape.name())
                                        .toList()
                                )) {
                            error(
                                matching.get(),
                                "builder requires matching constructor parameter names in persistent field order"
                            );
                            fullAvailable = false;
                        }
                    } else if (options.autoConstructor()) {
                        boolean manualHydration = constructors.stream()
                            .anyMatch(
                                c -> annotation(
                                    c.mods,
                                    "StorageConstructor",
                                    unit
                                ) != null
                            );
                        addFullConstructor(persistent, !manualHydration);
                        fullAvailable = true;
                    } else {
                        error(
                            type,
                            "builder requires autoConstructor=true or a matching full constructor"
                        );
                    }
                }
            }
            if (options.noArgsConstructor()
                && constructors.stream().noneMatch(c -> c.params.isEmpty())
                && !(options.autoConstructor() && persistent.isEmpty())) {
                if (fields.stream().anyMatch(f -> f.shape.blankFinal())) {
                    error(
                        type,
                        "a zero-argument constructor cannot initialize a blank final field"
                    );
                } else {
                    additions.append(
                        method(
                            maker.Modifiers(Flags.PUBLIC),
                            names.init,
                            null,
                            List.nil(),
                            List.nil()
                        )
                    );
                }
            }
            if (options.builder() && fullAvailable) {
                if (!type.typarams.isEmpty()) {
                    error(
                        type,
                        "builder currently supports non-generic entity classes (generic fields are supported)"
                    );
                } else if (signatures.contains("builder/0")
                    || type.defs.stream()
                        .anyMatch(
                            d -> d instanceof JCClassDecl c
                                && c.name.contentEquals("Builder")
                        )) {
                    error(
                        type,
                        "builder() or nested Builder is already declared; use builder=false to retain the custom builder"
                    );
                } else {
                    addBuilder(persistent);
                }
            }
            type.defs = type.defs.appendList(additions.toList());
        }

        private boolean matches(JCMethodDecl constructor, java.util.List<Member> members) {
            if (constructor.params.size() != members.size()) {
                return false;
            }
            for (int i = 0; i < members.size(); i++) {
                String a = canonicalType(constructor.params.get(i).vartype.toString());
                String b = canonicalType(members.get(i).tree.vartype.toString());
                if (!a.equals(b)) {
                    return false;
                }
            }
            return true;
        }

        private String canonicalType(String source) {
            String text = source.replaceAll("\\s+", "").replace("java.lang.", "");
            // Normalize explicitly imported type spellings, not arbitrary substring matches.
            for (var imp : unit.getImports()) {
                if (imp.isStatic()) {
                    continue;
                }
                String qualified = imp.getQualifiedIdentifier().toString();
                if (qualified.endsWith(".*")) {
                    continue;
                }
                String simple = qualified.substring(qualified.lastIndexOf('.') + 1);
                text = text.replaceAll(
                    "(?<![\\w$.])"
                        + java.util.regex.Pattern.quote(qualified)
                        + "(?![\\w$])",
                    java.util.regex.Matcher.quoteReplacement(simple)
                );
            }
            return text;
        }

        private void accessors(Member member, Options options) {
            var field = member.tree;
            var shape = member.shape;
            maker.at(field.pos);
            if (shape.getter(options) && signatures.add(shape.getterName() + "/0")) {
                additions.append(
                    method(
                        maker.Modifiers(Flags.PUBLIC),
                        names.fromString(shape.getterName()),
                        copier.copy(field.vartype),
                        List.nil(),
                        List.of(maker.Return(access(field.name)))
                    )
                );
            }
            if (shape.setter(options) && signatures.add(shape.setterName() + "/1")) {
                var parameter = param(names.fromString("value"), field.vartype, List.nil());
                additions.append(
                    method(
                        maker.Modifiers(Flags.PUBLIC),
                        names.fromString(shape.setterName()),
                        maker.TypeIdent(TypeTag.VOID),
                        List.of(parameter),
                        List.of(
                            maker.Exec(
                                maker.Assign(
                                    access(field.name),
                                    maker.Ident(parameter.name)
                                )
                            )
                        )
                    )
                );
            }
        }

        private JCMethodDecl method(
            JCModifiers mods,
            Name name,
            JCExpression returnType,
            List<JCVariableDecl> params,
            List<JCStatement> body
        ) {
            return maker.MethodDef(
                mods,
                name,
                returnType,
                List.nil(),
                params,
                List.nil(),
                maker.Block(0, body),
                null
            );
        }

        private JCExpression access(Name field) {
            return maker.Select(maker.Ident(names._this), field);
        }

        private JCVariableDecl param(
            Name name,
            JCExpression vartype,
            List<JCAnnotation> annotations
        ) {
            return maker.VarDef(
                maker.Modifiers(Flags.PARAMETER, annotations),
                name,
                copier.copy(vartype),
                null
            );
        }

        private JCExpression qualified(String fqn) {
            String[] parts = fqn.split("\\.");
            JCExpression value = maker.Ident(names.fromString(parts[0]));
            for (int i = 1; i < parts.length; i++) {
                value = maker.Select(value, names.fromString(parts[i]));
            }
            return value;
        }

        private JCAnnotation marker(String simple) {
            return maker.Annotation(qualified(PACKAGE + simple), List.nil());
        }

        private JCExpression memberValue(JCAnnotation a, String property) {
            if (a == null) {
                return null;
            }
            for (JCExpression arg : a.args) {
                if (arg instanceof JCAssign assignment
                    && assignment.lhs.toString().equals(property)) {
                    return assignment.rhs;
                }
            }
            return null;
        }

        private List<JCAnnotation> parameterAnnotations(Member member) {
            var field = member.tree;
            var result = new ListBuffer<JCAnnotation>();
            if (member.shape.identifier()) {
                result.append(marker("StorageIdentifier"));
            }
            if (annotation(field.mods, "StorageExtraIdentifier", unit) != null) {
                result.append(marker("StorageExtraIdentifier"));
            }
            JCAnnotation key = annotation(field.mods, "StorageKey", unit);
            if (key != null || !member.shape.identifier()) {
                var arguments = new ListBuffer<JCExpression>();
                if (key != null) {
                    for (JCExpression arg : key.args) {
                        if (!(arg instanceof JCAssign assignment
                            && assignment.lhs.toString().equals("key"))) {
                            arguments.append(copier.copy(arg));
                        }
                    }
                }
                var original = memberValue(key, "key");
                JCExpression explicit = member.shape.identifier()
                    ? maker.Literal("_id")
                    : original == null
                        || (original instanceof JCLiteral literal
                            && "".equals(literal.getValue()))
                                ? maker.Literal(member.shape.name())
                                : copier.copy(original);
                arguments.prepend(maker.Assign(maker.Ident(names.fromString("key")), explicit));
                result.append(
                    maker.Annotation(qualified(PACKAGE + "StorageKey"), arguments.toList())
                );
            }
            return result.toList();
        }

        private void addFullConstructor(java.util.List<Member> persistent, boolean hydration) {
            maker.at(type.pos);
            var parameters = new ListBuffer<JCVariableDecl>();
            var body = new ListBuffer<JCStatement>();
            for (Member member : persistent) {
                var f = member.tree;
                parameters.append(
                    param(
                        f.name,
                        f.vartype,
                        hydration ? parameterAnnotations(member) : List.nil()
                    )
                );
                body.append(maker.Exec(maker.Assign(access(f.name), maker.Ident(f.name))));
            }
            var mods = maker.Modifiers(
                Flags.PUBLIC,
                hydration ? List.of(marker("StorageConstructor")) : List.nil()
            );
            additions.append(method(mods, names.init, null, parameters.toList(), body.toList()));
        }

        /**
         * Explicit constructor values take precedence. Builder defaults are restricted to safely
         * copied literals.
         */
        private BuilderDefault builderDefault(Member member) {
            var f = member.tree;
            if (member.shape.identifier()) {
                return new BuilderDefault(null, true);
            }
            if (f.init != null) {
                boolean safe = f.init instanceof JCLiteral
                    || f.init instanceof JCUnary u
                        && (u.getTag() == JCTree.Tag.NEG
                            || u.getTag() == JCTree.Tag.POS)
                        && u.arg instanceof JCLiteral;
                return safe
                    ? new BuilderDefault(copier.copy(f.init), false)
                    : new BuilderDefault(null, true);
            }
            var value = memberValue(annotation(f.mods, "StorageKey", unit), "defaultValue");
            if (value == null) {
                return new BuilderDefault(null, false);
            }
            if (!(value instanceof JCLiteral literal
                && literal.getValue() instanceof String text)) {
                return new BuilderDefault(null, true);
            }
            if (text.isEmpty()) {
                return new BuilderDefault(null, false);
            }
            try {
                JCExpression expression = switch (canonicalType(f.vartype.toString())) {
                case "String" -> maker.Literal(text);
                case "boolean", "Boolean" -> {
                    if (!Set.of("true", "false").contains(text)) {
                        throw new IllegalArgumentException();
                    }
                    yield maker.Literal(Boolean.parseBoolean(text));
                }
                case "byte", "Byte" ->
                    maker.TypeCast(
                        maker.TypeIdent(TypeTag.BYTE),
                        maker.Literal((int) Byte.parseByte(text))
                    );
                case "short", "Short" ->
                    maker.TypeCast(
                        maker.TypeIdent(TypeTag.SHORT),
                        maker.Literal((int) Short.parseShort(text))
                    );
                case "int", "Integer" -> maker.Literal(Integer.parseInt(text));
                case "long", "Long" -> maker.Literal(Long.parseLong(text));
                case "float", "Float" -> {
                    float number = Float.parseFloat(text);
                    if (!Float.isFinite(number)) {
                        throw new IllegalArgumentException();
                    }
                    yield maker.Literal(number);
                }
                case "double", "Double" -> {
                    double number = Double.parseDouble(text);
                    if (!Double.isFinite(number)) {
                        throw new IllegalArgumentException();
                    }
                    yield maker.Literal(number);
                }
                case "char", "Character" -> {
                    if (text.length() != 1) {
                        throw new IllegalArgumentException();
                    }
                    yield maker.Literal(TypeTag.CHAR, (int) text.charAt(0));
                }
                default -> {
                    String raw = f.vartype.toString().replaceAll("\\s+", "");
                    if (knownType(raw, "java.math.BigInteger")) {
                        new java.math.BigInteger(text);
                        yield maker.NewClass(
                            null,
                            List.nil(),
                            qualified("java.math.BigInteger"),
                            List.of(maker.Literal(text)),
                            null
                        );
                    }
                    if (knownType(raw, "java.math.BigDecimal")) {
                        new java.math.BigDecimal(text);
                        yield maker.NewClass(
                            null,
                            List.nil(),
                            qualified("java.math.BigDecimal"),
                            List.of(maker.Literal(text)),
                            null
                        );
                    }
                    if (knownType(raw, "java.util.UUID")) {
                        java.util.UUID.fromString(text);
                        yield maker.Apply(
                            List.nil(),
                            qualified("java.util.UUID.fromString"),
                            List.of(maker.Literal(text))
                        );
                    }
                    yield null;
                }
                };
                return new BuilderDefault(expression, expression == null);
            } catch (IllegalArgumentException invalid) {
                error(f, "invalid builder defaultValue for " + f.vartype + ": " + text);
                return new BuilderDefault(null, true);
            }
        }

        private boolean knownType(String source, String qualifiedName) {
            if (source.equals(qualifiedName)) {
                return true;
            }
            if (!source.equals(qualifiedName.substring(qualifiedName.lastIndexOf('.') + 1))) {
                return false;
            }
            return unit.getImports().stream()
                .anyMatch(
                    i -> !i.isStatic()
                        && i.getQualifiedIdentifier()
                            .toString()
                            .equals(qualifiedName)
                );
        }

        private void addBuilder(java.util.List<Member> persistent) {
            maker.at(type.pos);
            var members = new ListBuffer<JCTree>();
            var args = new ListBuffer<JCExpression>();
            var checks = new ListBuffer<JCStatement>();
            var usedNames = new HashSet<String>();
            persistent.forEach(f -> usedNames.add(f.shape.name()));
            Name builderName = names.fromString("Builder");
            for (Member member : persistent) {
                var f = member.tree;
                var shape = member.shape;
                var def = builderDefault(member);
                members.append(
                    maker.VarDef(
                        maker.Modifiers(Flags.PRIVATE),
                        f.name,
                        copier.copy(f.vartype),
                        def.expression
                    )
                );
                Name flag = null;
                if (def.required) {
                    String candidate = "$meteor$set$" + f.name;
                    while (!usedNames.add(candidate)) {
                        candidate += "$";
                    }
                    flag = names.fromString(candidate);
                    members.append(
                        maker.VarDef(
                            maker.Modifiers(Flags.PRIVATE),
                            flag,
                            maker.TypeIdent(TypeTag.BOOLEAN),
                            null
                        )
                    );
                    String message = "Builder requires explicit "
                        + f.name
                        + (shape.identifier() ? " identifier" : " value");
                    checks.append(
                        maker.If(
                            maker.Unary(JCTree.Tag.NOT, access(flag)),
                            maker.Throw(
                                maker.NewClass(
                                    null,
                                    List.nil(),
                                    qualified("java.lang.IllegalStateException"),
                                    List.of(maker.Literal(message)),
                                    null
                                )
                            ),
                            null
                        )
                    );
                }
                var statements = new ListBuffer<JCStatement>();
                statements.append(
                    maker.Exec(
                        maker.Assign(
                            access(f.name),
                            maker.Ident(names.fromString("value"))
                        )
                    )
                );
                if (flag != null) {
                    statements.append(maker.Exec(maker.Assign(access(flag), maker.Literal(true))));
                }
                statements.append(maker.Return(maker.Ident(names._this)));
                members.append(
                    method(
                        maker.Modifiers(Flags.PUBLIC),
                        f.name,
                        maker.Ident(builderName),
                        List.of(param(names.fromString("value"), f.vartype, List.nil())),
                        statements.toList()
                    )
                );
                JCExpression argument = access(f.name);
                if (shape.identifier() && !(f.vartype instanceof JCPrimitiveTypeTree)) {
                    argument = maker.Apply(
                        List.nil(),
                        qualified("java.util.Objects.requireNonNull"),
                        List.of(
                            argument,
                            maker.Literal(
                                "Identifier " + f.name + " cannot be null"
                            )
                        )
                    );
                }
                args.append(argument);
            }
            checks.append(
                maker.Return(
                    maker.NewClass(
                        null,
                        List.nil(),
                        maker.Ident(type.name),
                        args.toList(),
                        null
                    )
                )
            );
            members.append(
                method(
                    maker.Modifiers(Flags.PUBLIC),
                    names.fromString("build"),
                    maker.Ident(type.name),
                    List.nil(),
                    checks.toList()
                )
            );
            members.prepend(
                method(
                    maker.Modifiers(Flags.PRIVATE),
                    names.init,
                    null,
                    List.nil(),
                    List.nil()
                )
            );
            additions.append(
                maker.ClassDef(
                    maker.Modifiers(Flags.PUBLIC | Flags.STATIC | Flags.FINAL),
                    builderName,
                    List.nil(),
                    null,
                    List.nil(),
                    members.toList()
                )
            );
            additions.append(
                method(
                    maker.Modifiers(Flags.PUBLIC | Flags.STATIC),
                    names.fromString("builder"),
                    maker.Ident(builderName),
                    List.nil(),
                    List.of(
                        maker.Return(
                            maker.NewClass(
                                null,
                                List.nil(),
                                maker.Ident(builderName),
                                List.nil(),
                                null
                            )
                        )
                    )
                )
            );
        }
    }
}
