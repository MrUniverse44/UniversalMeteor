package me.blueslime.meteor.storage.processor;

import me.blueslime.meteor.core.api.NamespacedKey;
import me.blueslime.meteor.storage.interfaces.*;
import me.blueslime.meteor.storage.api.UniquePolicy;
import javax.annotation.processing.ProcessingEnvironment;
import javax.lang.model.element.*;
import javax.lang.model.type.*;
import javax.tools.Diagnostic;
import java.io.*;
import java.util.*;

/**
 * Standard JSR 269 companion generation, no javac internal APIs or reflective construction at
 * runtime.
 */
final class StorageCompanionGenerator {
    private static final String SERIAL = "me.blueslime.meteor.serialization.api.Codecs.";
    private static final String STORAGE = "me.blueslime.meteor.storage.codec.StorageCodecs.";
    private final ProcessingEnvironment env;

    StorageCompanionGenerator(ProcessingEnvironment env) {
        this.env = env;
    }

    private record Member(
        Element element,
        String name,
        String key,
        TypeMirror type,
        String boxed,
        String codec,
        boolean identity,
        boolean secondary,
        boolean optional,
        boolean nullable,
        boolean optionalType,
        String defaultValue,
        String getter,
        boolean indexed,
        boolean unindexed,
        UniquePolicy uniquePolicy,
        List<String> indexedPaths,
        boolean indexElements
    ) {}

    private static final class Invalid extends Exception {
        final Element element;

        Invalid(Element e, String message) {
            super(message);
            element = e;
        }
    }

    private static Invalid bad(Element e, String m) {
        return new Invalid(e, m);
    }

    void generate(TypeElement type, StorageCodecModel model) {
        try {
            write(type, model);
        } catch (Invalid ex) {
            env.getMessager().printMessage(Diagnostic.Kind.ERROR, ex.getMessage(), ex.element);
        } catch (IOException | RuntimeException ex) {
            env.getMessager()
                .printMessage(
                    Diagnostic.Kind.ERROR,
                    "Storage companion generation failed: " + ex.getMessage(),
                    type
                );
        }
    }

    private void write(TypeElement type, StorageCodecModel model) throws IOException, Invalid {
        if (type.getNestingKind() != NestingKind.TOP_LEVEL
            || !type.getTypeParameters().isEmpty()
            || type.getModifiers().contains(Modifier.ABSTRACT)
            || !(type.getKind() == ElementKind.CLASS || type.getKind() == ElementKind.RECORD)) {
            throw bad(
                type,
                "Generated codec requires a concrete, non-generic top-level class or record"
            );
        }
        try {
            NamespacedKey.parse(model.collection());
            if (model.version() < 1) {
                throw new IllegalArgumentException();
            }
        } catch (IllegalArgumentException ex) {
            throw bad(type, "Invalid storage collection or version");
        }
        boolean record = type.getKind() == ElementKind.RECORD;
        var raw = fieldCandidates(type, record);
        var members = new ArrayList<Member>();
        var keys = new HashSet<String>();
        var names = new HashSet<String>();
        Member id = null;
        for (var candidate : raw) {
            Element e = candidate.element();
            TypeMirror memberType = candidate.type();
            if (e.getModifiers().contains(Modifier.STATIC)
                || e.getModifiers().contains(Modifier.TRANSIENT)
                || e.getAnnotation(StorageIgnore.class) != null) {
                continue;
            }
            var identifier = e.getAnnotation(StorageIdentifier.class) != null;
            var metadata = e.getAnnotation(StorageKey.class);
            String name = e.getSimpleName().toString();
            String key = identifier
                ? "_id"
                : metadata == null || metadata.key().isEmpty() ? name : metadata.key();
            if (identifier
                && metadata != null
                && !metadata.key().isEmpty()
                && !metadata.key().equals("_id")) {
                throw bad(e, "Primary identifier maps to _id");
            }
            if (key.isBlank()
                || key.length() > 256
                || !keys.add(key)
                || !names.add(name)
                || (!identifier && key.equals("_id"))) {
                throw bad(e, "Invalid or duplicate storage key: " + key);
            }
            boolean secondary = e.getAnnotation(StorageExtraIdentifier.class) != null;
            if (identifier && secondary) {
                throw bad(e, "Primary and secondary identifier conflict");
            }
            if (metadata != null
                && metadata.indexed()
                && (metadata.unindexed()
                    || metadata.indexedPaths().length > 0
                    || metadata.indexElements())) {
                throw bad(e, "Conflicting index options");
            }
            List<String> indexedPaths = metadata == null ? List.of() : List.of(metadata.indexedPaths());
            boolean indexElements = metadata != null && metadata.indexElements();
            if (identifier
                && (!indexedPaths.isEmpty()
                    || indexElements
                    || metadata != null && metadata.unindexed())) {
                throw bad(e, "Primary identity requires scalar index");
            }
            try {
                for (String path : indexedPaths) {
                    var segments = new ArrayList<String>();
                    segments.add(key);
                    segments.addAll(Arrays.asList(path.split("\\.", -1)));
                    new me.blueslime.meteor.storage.api.StoragePath(segments);
                }
            } catch (IllegalArgumentException invalid) {
                throw bad(e, "Invalid nested index path: " + invalid.getMessage());
            }
            boolean optional = metadata != null && metadata.optional();
            String defaultValue = metadata == null ? "" : metadata.defaultValue();
            StorageKey constructorMetadata = constructorMetadata(type, name, key);
            if (constructorMetadata != null) {
                optional |= constructorMetadata.optional();
                String parameterDefault = constructorMetadata.defaultValue();
                if (!parameterDefault.isEmpty()) {
                    if (!defaultValue.isEmpty() && !defaultValue.equals(parameterDefault)) {
                        throw bad(e, "Conflicting field/constructor default");
                    }
                    defaultValue = parameterDefault;
                }
            }
            UniquePolicy unique = metadata == null ? UniquePolicy.NONE : metadata.unique();
            if (identifier && unique != UniquePolicy.NONE) {
                throw bad(e, "Primary identity already unique");
            }
            boolean optionalType = memberType.toString().startsWith("java.util.Optional<");
            if (identifier && (optional || !defaultValue.isEmpty() || optionalType)) {
                throw bad(e, "Primary identifier cannot be optional");
            }
            if (optional && memberType.getKind().isPrimitive() && defaultValue.isEmpty()) {
                throw bad(e, "Optional primitive requires explicit defaultValue");
            }
            String codec = adapter(e);
            if (codec == null) {
                codec = codec(memberType, e);
            }
            if (!defaultValue.isEmpty() && e.getAnnotation(StorageAdapter.class) == null) {
                validateLiteral(e, memberType, defaultValue);
            }
            if (identifier
                && e.getAnnotation(StorageAdapter.class) == null
                && !identifierType(memberType)) {
                throw bad(
                    e,
                    "Primary identifier codec must encode a string or number; provide an explicit adapter for custom IDs"
                );
            }
            String getter = record ? "value." + name + "()" : getter(type, e, memberType);
            var m = new Member(
                e,
                name,
                key,
                memberType,
                boxed(memberType),
                codec,
                identifier,
                secondary,
                optional,
                optional && !memberType.getKind().isPrimitive() && !optionalType,
                optionalType,
                defaultValue,
                getter,
                metadata != null && metadata.indexed(),
                metadata != null && metadata.unindexed(),
                unique,
                indexedPaths,
                indexElements
            );
            if (identifier) {
                if (id != null) {
                    throw bad(type, "Exactly one primary identifier is required");
                }
                id = m;
            }
            members.add(m);
        }
        if (id == null) {
            throw bad(type, "Generated codec requires one @StorageIdentifier");
        }
        String factory = factory(type, members, record);
        String pkg = env.getElementUtils().getPackageOf(type).getQualifiedName().toString();
        String modelName = type.getQualifiedName().toString(),
            companion = type.getSimpleName() + "StorageCodec";
        String full = pkg.isEmpty() ? companion : pkg + "." + companion;
        var source = new StringBuilder();
        if (!pkg.isEmpty()) {
            source.append("package ").append(pkg).append(";\n\n");
        }
        // Java source contains the exact schema and direct accessors, no runtime reflection.
        source.append(
            "import me.blueslime.meteor.storage.api.*;\nimport me.blueslime.meteor.storage.codec.*;\n"
        )
            .append("import me.blueslime.meteor.serialization.api.DataValue;\n")
            .append("public final class ")
            .append(companion)
            .append(" implements StorageCodec<")
            .append(modelName)
            .append(",")
            .append(id.boxed)
            .append("> {\n");
        for (var m : members) {
            source.append(" public static final StorageField<")
                .append(m.boxed)
                .append("> FIELD_")
                .append(m.name)
                .append(" = ");
            if (m.identity) {
                source.append("StorageField.id(").append(m.codec).append(")");
            } else {
                source.append("StorageCodecs.field(")
                    .append(quote(m.key))
                    .append(",")
                    .append(m.codec)
                    .append(",")
                    .append(!m.optional)
                    .append(",")
                    .append(m.nullable)
                    .append(",")
                    .append(m.secondary)
                    .append(",")
                    .append(quote(m.defaultValue))
                    .append(",")
                    .append(m.optionalType)
                    .append(")")
                    .append(
                        m.uniquePolicy == UniquePolicy.EXACT
                            ? ".unique()"
                            : m.uniquePolicy == UniquePolicy.ALIAS
                                ? ".uniqueAlias()"
                                : ""
                    )
                    .append(m.indexed ? ".indexed()" : m.unindexed ? ".unindexed()" : "");
            }
            for (String path : m.indexedPaths) {
                source.append(".indexPath(")
                    .append(
                        String.join(
                            ",",
                            Arrays.stream(path.split("\\.", -1))
                                .map(StorageCompanionGenerator::quote)
                                .toList()
                        )
                    )
                    .append(")");
            }
            if (m.indexElements) {
                source.append(".indexElements()");
            }
            source.append(";\n");
        }
        source.append(" public static final ")
            .append(companion)
            .append(" INSTANCE = new ")
            .append(companion)
            .append("();\n")
            .append(" private final StorageCodec<")
            .append(modelName)
            .append(",")
            .append(id.boxed)
            .append("> delegate;\n public ")
            .append(companion)
            .append("(){\n")
            .append(" delegate=StorageCodecs.builder(")
            .append(modelName)
            .append(".class,me.blueslime.meteor.core.api.NamespacedKey.parse(")
            .append(quote(model.collection()))
            .append("),")
            .append(model.version())
            .append(",FIELD_")
            .append(id.name)
            .append(",value->")
            .append(id.getter)
            .append(",")
            .append(factory)
            .append(")\n");
        for (var m : members) {
            if (!m.identity) {
                source.append(" .field(FIELD_")
                    .append(m.name)
                    .append(",value->")
                    .append(m.getter)
                    .append(")\n");
            }
        }
        source.append(" .build();\n }\n public Class<")
            .append(modelName)
            .append("> type(){return ")
            .append(modelName)
            .append(".class;}\n")
            .append(
                " public StorageSchema schema(){return delegate.schema();}\n public StorageField<"
            )
            .append(id.boxed)
            .append("> identifier(){return FIELD_")
            .append(id.name)
            .append(";}\n")
            .append(" public DataValue.ObjectValue encode(")
            .append(modelName)
            .append(" value){return delegate.encode(value);}\n")
            .append(" public ")
            .append(modelName)
            .append(
                " decode(DataValue.ObjectValue document){return delegate.decode(document);}\n}\n"
            );
        try (Writer writer = env.getFiler().createSourceFile(full, type).openWriter()) {
            writer.write(source.toString());
        }
    }

    private String boxed(TypeMirror type) {
        return type.getKind().isPrimitive()
            ? env.getTypeUtils().boxedClass((PrimitiveType) type).getQualifiedName().toString()
            : type.toString();
    }

    private String codec(TypeMirror type, Element owner) throws Invalid {
        String name = boxed(type);
        String simple = switch (name) {
        case "java.lang.String" -> SERIAL + "STRING";
        case "java.lang.Integer" -> SERIAL + "INT";
        case "java.lang.Long" -> SERIAL + "LONG";
        case "java.lang.Boolean" -> SERIAL + "BOOLEAN";
        case "java.util.UUID" -> SERIAL + "UUID";
        case "java.math.BigDecimal" -> SERIAL + "DECIMAL";
        case "java.math.BigInteger" -> STORAGE + "BIG_INTEGER";
        case "byte[]" -> STORAGE + "BINARY";
        case "java.lang.Double" -> STORAGE + "DOUBLE";
        case "java.lang.Float" -> STORAGE + "FLOAT";
        case "java.lang.Byte" -> STORAGE + "BYTE";
        case "java.lang.Short" -> STORAGE + "SHORT";
        case "java.lang.Character" -> STORAGE + "CHAR";
        case "me.blueslime.meteor.core.api.NamespacedKey" -> STORAGE + "NAMESPACED_KEY";
        case "me.blueslime.meteor.serialization.api.DataValue" -> SERIAL + "VALUE";
        default -> null;
        };
        if (simple != null) {
            return simple;
        }
        if (type instanceof DeclaredType d && d.asElement().getKind() == ElementKind.ENUM) {
            return SERIAL + "enumeration(" + name + ".class)";
        }
        validateCompound(type, owner);
        // Scope owns a cached type graph for complex fields. Root access/constructor remains
        // direct.
        return "StorageTypeCodecs.resolve(new StorageTypeRef<" + name + ">(){})";
    }

    private String adapter(Element e) throws Invalid {
        StorageAdapter adapter = e.getAnnotation(StorageAdapter.class);
        if (adapter == null) {
            return null;
        }
        TypeMirror provider;
        try {
            adapter.value();
            throw bad(e, "Cannot resolve storage adapter");
        } catch (MirroredTypeException resolved) {
            provider = resolved.getTypeMirror();
        }
        if (!(provider instanceof DeclaredType d)
            || d.asElement().getModifiers().contains(Modifier.ABSTRACT)) {
            throw bad(e, "Storage adapter must be a concrete codec");
        }
        return "new " + provider + "()";
    }

    private void validateCompound(TypeMirror type, Element owner) throws Invalid {
        if (type instanceof ArrayType array) {
            TypeMirror element = array.getComponentType();
            if (!element.getKind().isPrimitive()) {
                validateCompound(element, owner);
            }
            return;
        }
        if (!(type instanceof DeclaredType d)) {
            throw bad(
                owner,
                "No generated built-in codec for " + type + "; register a typed adapter"
            );
        }
        var raw = (TypeElement) d.asElement();
        String name = raw.getQualifiedName().toString();
        if (raw.getKind() == ElementKind.ENUM) {
            return;
        }
        var args = d.getTypeArguments();
        if (!args.isEmpty()) {
            for (TypeMirror argument : args) {
                validateCompound(argument, owner);
            }
        }
        Set<String> known = Set.of(
            "java.lang.String",
            "java.lang.Boolean",
            "java.lang.Character",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.lang.Object",
            "java.math.BigInteger",
            "java.math.BigDecimal",
            "java.util.UUID",
            "java.time.Instant",
            "java.time.Duration",
            "java.time.LocalDate",
            "java.time.LocalDateTime",
            "java.time.OffsetDateTime",
            "java.util.Optional",
            "java.util.List",
            "java.util.Set",
            "java.util.Map",
            "java.util.Collection",
            "java.util.ArrayList",
            "java.util.LinkedList",
            "java.util.HashSet",
            "java.util.LinkedHashSet",
            "java.util.TreeSet",
            "java.util.SortedSet",
            "java.util.NavigableSet",
            "java.util.Deque",
            "java.util.Queue",
            "java.util.ArrayDeque",
            "java.util.HashMap",
            "java.util.LinkedHashMap",
            "java.util.TreeMap",
            "java.util.SortedMap",
            "java.util.NavigableMap",
            "java.util.concurrent.CopyOnWriteArrayList",
            "java.util.concurrent.CopyOnWriteArraySet",
            "java.util.concurrent.ConcurrentMap",
            "java.util.concurrent.ConcurrentHashMap",
            "me.blueslime.meteor.core.api.NamespacedKey",
            "me.blueslime.meteor.serialization.api.DataValue"
        );
        if (known.contains(name)) {
            if (!raw.getTypeParameters().isEmpty() && args.isEmpty()) {
                throw bad(owner, "Raw generic codec requires concrete type arguments");
            }
            return;
        }
        if (name.startsWith("java.")
            || name.startsWith("javax.")
            || name.startsWith("jdk.")
            || raw.getKind() == ElementKind.INTERFACE
            || raw.getModifiers().contains(Modifier.ABSTRACT)
            || (!raw.getTypeParameters().isEmpty() && args.isEmpty())) {
            throw bad(
                owner,
                "No generated built-in codec for " + type + "; register a typed adapter"
            );
        }
    }

    private boolean identifierType(TypeMirror type) {
        String name = boxed(type);
        return Set.of(
            "java.lang.String",
            "java.lang.Character",
            "java.lang.Byte",
            "java.lang.Short",
            "java.lang.Integer",
            "java.lang.Long",
            "java.lang.Float",
            "java.lang.Double",
            "java.math.BigInteger",
            "java.math.BigDecimal",
            "java.util.UUID",
            "me.blueslime.meteor.core.api.NamespacedKey"
        )
            .contains(name)
            || (type instanceof DeclaredType d && d.asElement().getKind() == ElementKind.ENUM);
    }

    private StorageKey constructorMetadata(TypeElement owner, String memberName, String key)
        throws Invalid {
        StorageKey result = null;
        var constructors = owner.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.CONSTRUCTOR)
            .map(ExecutableElement.class::cast)
            .toList();
        for (var constructor : constructors) {
            boolean canonical = owner.getKind() == ElementKind.RECORD
                && constructor.getParameters().size() == owner.getRecordComponents().size();
            if (canonical) {
                for (int i = 0; i < constructor.getParameters().size(); i++) {
                    if (!env.getTypeUtils()
                        .isSameType(
                            constructor.getParameters().get(i).asType(),
                            owner.getRecordComponents().get(i).asType()
                        )) {
                        canonical = false;
                    }
                }
            }
            if (!canonical && constructor.getAnnotation(StorageConstructor.class) == null) {
                continue;
            }
            for (var parameter : constructor.getParameters()) {
                var metadata = parameter.getAnnotation(StorageKey.class);
                if (metadata == null) {
                    continue;
                }
                boolean matches = parameter.getAnnotation(StorageIdentifier.class) != null
                    ? key.equals("_id")
                    : !metadata.key().isEmpty()
                        ? metadata.key().equals(key)
                        : parameter.getSimpleName().contentEquals(memberName);
                if (matches) {
                    if (result != null && !result.defaultValue().equals(metadata.defaultValue())) {
                        throw bad(parameter, "Conflicting constructor defaults");
                    }
                    result = metadata;
                }
            }
        }
        return result;
    }

    private void validateLiteral(Element e, TypeMirror memberType, String value) throws Invalid {
        String type = boxed(memberType);
        try {
            switch (type) {
            case "java.lang.Integer" -> Integer.parseInt(value);
            case "java.lang.Long" -> Long.parseLong(value);
            case "java.lang.Short" -> Short.parseShort(value);
            case "java.lang.Byte" -> Byte.parseByte(value);
            case "java.lang.Double" -> {
                if (!Double.isFinite(Double.parseDouble(value))) {
                    throw new IllegalArgumentException();
                }
            }
            case "java.lang.Float" -> {
                if (!Float.isFinite(Float.parseFloat(value))) {
                    throw new IllegalArgumentException();
                }
            }
            case "java.lang.Boolean" -> {
                if (!value.equals("true") && !value.equals("false")) {
                    throw new IllegalArgumentException();
                }
            }
            case "java.util.UUID" -> java.util.UUID.fromString(value);
            case "java.math.BigDecimal" -> new java.math.BigDecimal(value);
            case "java.math.BigInteger" -> new java.math.BigInteger(value);
            default -> {
            }
            }
        } catch (IllegalArgumentException ex) {
            throw bad(e, "Invalid explicit scalar default for " + type);
        }
    }

    private record Candidate(
        Element element,
        TypeMirror type
    ) {}

    private List<Candidate> fieldCandidates(TypeElement type, boolean record) {
        var result = new ArrayList<Candidate>();
        if (record) {
            for (var component : type.getRecordComponents()) {
                result.add(new Candidate(component, component.asType()));
            }
            return result;
        }
        var hierarchy = new ArrayList<DeclaredType>();
        DeclaredType level = (DeclaredType) type.asType();
        while (true) {
            hierarchy.add(level);
            DeclaredType next = null;
            for (TypeMirror parent : env.getTypeUtils().directSupertypes(level)) {
                if (parent instanceof DeclaredType d
                    && d.asElement().getKind() == ElementKind.CLASS) {
                    if (!((TypeElement) d.asElement())
                        .getQualifiedName()
                        .contentEquals("java.lang.Object")) {
                        next = d;
                    }
                    break;
                }
            }
            if (next == null) {
                break;
            }
            level = next;
        }
        for (DeclaredType owner : hierarchy.reversed()) {
            for (Element element : owner.asElement().getEnclosedElements()) {
                if (element.getKind() == ElementKind.FIELD) {
                    result.add(
                        new Candidate(element, env.getTypeUtils().asMemberOf(owner, element))
                    );
                }
            }
        }
        return result;
    }

    private boolean accessible(TypeElement owner, Element member) {
        if (member.getModifiers().contains(Modifier.PUBLIC)) {
            return true;
        }
        if (member.getModifiers().contains(Modifier.PRIVATE)) {
            return false;
        }
        return env.getElementUtils()
            .getPackageOf(owner)
            .equals(env.getElementUtils().getPackageOf(member));
    }

    private ExecutableType resolvedMethod(TypeElement owner, ExecutableElement method) {
        return (ExecutableType) env.getTypeUtils().asMemberOf((DeclaredType) owner.asType(), method);
    }

    private String getter(TypeElement owner, Element field, TypeMirror type) throws Invalid {
        String n = field.getSimpleName().toString();
        if (accessible(owner, field)) {
            return "value." + n;
        }
        String prop = property(field, type),
            suffix = Character.toUpperCase(prop.charAt(0)) + prop.substring(1);
        for (var e : env.getElementUtils().getAllMembers(owner)) {
            if (e instanceof ExecutableElement m
                && m.getKind() == ElementKind.METHOD
                && (m.getSimpleName().contentEquals("get" + suffix)
                    || m.getSimpleName().contentEquals("is" + suffix))
                && accessible(owner, m)
                && !m.getModifiers().contains(Modifier.STATIC)
                && m.getParameters().isEmpty()
                && env.getTypeUtils()
                    .isSameType(resolvedMethod(owner, m).getReturnType(), type)) {
                return "value." + m.getSimpleName() + "()";
            }
        }
        throw bad(
            field,
            "Generated codec needs accessible field or getter (use explicit reflective codec if unavailable)"
        );
    }

    private String property(Element f, TypeMirror type) {
        String n = f.getSimpleName().toString();
        return type.getKind() == TypeKind.BOOLEAN
            && n.startsWith("is")
            && n.length() > 2
            && Character.isUpperCase(n.charAt(2))
                ? n.substring(2)
                : n;
    }

    private String setter(TypeElement owner, Member member) throws Invalid {
        var f = member.element;
        if (f.getModifiers().contains(Modifier.FINAL)) {
            throw bad(f, "Final field must be mapped by constructor");
        }
        if (accessible(owner, f)) {
            return "value." + member.name + "=values.get(FIELD_" + member.name + ");";
        }
        var prop = property(f, member.type);
        var methodName = "set" + Character.toUpperCase(prop.charAt(0)) + prop.substring(1);
        for (var e : env.getElementUtils().getAllMembers(owner)) {
            if (e instanceof ExecutableElement m
                && m.getKind() == ElementKind.METHOD
                && m.getSimpleName().contentEquals(methodName)
                && accessible(owner, m)
                && !m.getModifiers().contains(Modifier.STATIC)
                && m.getParameters().size() == 1
                && env.getTypeUtils()
                    .isSameType(
                        resolvedMethod(owner, m).getParameterTypes().getFirst(),
                        member.type
                    )) {
                return "value." + methodName + "(values.get(FIELD_" + member.name + "));";
            }
        }
        throw bad(
            f,
            "Generated codec needs accessible setter or constructor mapping (use explicit reflective codec if unavailable)"
        );
    }

    private String factory(TypeElement model, List<Member> members, boolean record) throws Invalid {
        var byName = new HashMap<String, Member>();
        var byKey = new HashMap<String, Member>();
        for (var m : members) {
            byName.put(m.name, m);
            byKey.put(m.key, m);
        }
        if (record) {
            var args = new ArrayList<String>();
            for (var field : model.getRecordComponents()) {
                var m = byName.get(field.getSimpleName().toString());
                args.add(
                    m == null
                        ? javaDefault(field.asType())
                        : "values.get(FIELD_" + m.name + ")"
                );
            }
            return "values->new " + model.getQualifiedName() + "(" + String.join(",", args) + ")";
        }
        var constructors = model.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.CONSTRUCTOR)
            .map(ExecutableElement.class::cast)
            .toList();
        var annotated = constructors.stream()
            .filter(e -> e.getAnnotation(StorageConstructor.class) != null)
            .toList();
        if (annotated.size() > 1) {
            throw bad(model, "Multiple storage constructors");
        }
        var constructor = annotated.isEmpty()
            ? constructors.stream()
                .filter(
                    c -> !c.getModifiers().contains(Modifier.PRIVATE)
                        && c.getParameters().isEmpty()
                )
                .findFirst()
                .orElse(null)
            : annotated.getFirst();
        if (constructor == null) {
            // AST-generated full constructors may not carry an annotation. Require unambiguous
            // matching names/types.
            constructor = constructors.stream()
                .filter(
                    c -> !c.getModifiers().contains(Modifier.PRIVATE)
                        && c.getParameters().size() == members.size()
                        && c.getParameters().stream()
                            .allMatch(
                                p -> byName.containsKey(
                                    p.getSimpleName()
                                        .toString()
                                )
                                    && env.getTypeUtils()
                                        .isSameType(
                                            p
                                                .asType(),
                                            byName
                                                .get(
                                                    p.getSimpleName()
                                                        .toString()
                                                ).type
                                        )
                            )
                )
                .findFirst()
                .orElse(null);
        }
        if (constructor == null || constructor.getModifiers().contains(Modifier.PRIVATE)) {
            throw bad(model, "Accessible no-args or storage constructor required");
        }
        var consumed = new HashSet<Member>();
        var args = new ArrayList<String>();
        for (var param : constructor.getParameters()) {
            var key = param.getAnnotation(StorageKey.class);
            var m = param.getAnnotation(StorageIdentifier.class) != null
                ? byKey.get("_id")
                : key != null && !key.key().isEmpty()
                    ? byKey.get(key.key())
                    : byName.get(param.getSimpleName().toString());
            if (m == null
                || !consumed.add(m)
                || !env.getTypeUtils().isSameType(param.asType(), m.type)) {
                throw bad(param, "Invalid constructor mapping");
            }
            args.add("values.get(FIELD_" + m.name + ")");
        }
        var expr = new StringBuilder("values->{var value=new ")
            .append(model.getQualifiedName())
            .append("(")
            .append(String.join(",", args))
            .append(");");
        for (var m : members) {
            if (!consumed.contains(m)) {
                expr.append(setter(model, m));
            }
        }
        return expr.append("return value;}").toString();
    }

    private static String javaDefault(TypeMirror type) {
        return switch (type.getKind()) {
        case BOOLEAN -> "false";
        case CHAR -> "(char)0";
        case BYTE -> "(byte)0";
        case SHORT -> "(short)0";
        case INT -> "0";
        case LONG -> "0L";
        case FLOAT -> "0F";
        case DOUBLE -> "0D";
        default -> "null";
        };
    }

    private static String quote(String value) {
        var out = new StringBuilder().append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
            case '"' -> out.append("\\\"");
            case '\\' -> out.append("\\\\");
            case '\n' -> out.append("\\n");
            case '\r' -> out.append("\\r");
            case '\t' -> out.append("\\t");
            default -> {
                if (c < 32) {
                    out.append(String.format("\\u%04x", (int) c));
                } else {
                    out.append(c);
                }
            }
            }
        }
        return out.append('"').toString();
    }
}
