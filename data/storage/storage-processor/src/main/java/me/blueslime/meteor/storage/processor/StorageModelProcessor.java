package me.blueslime.meteor.storage.processor;

import me.blueslime.meteor.storage.interfaces.*;

import javax.annotation.processing.*;
import javax.lang.model.SourceVersion;
import javax.lang.model.element.*;
import javax.lang.model.type.TypeKind;
import javax.tools.Diagnostic;
import java.util.*;

/**
 * First portable pass: diagnose identity/schema problems on opted-in mutable entities, and warn
 * (rather than reject) about ambiguity on existing StorageObject models.
 * Explicit @StorageCodecModel opts into a generated typed companion. Legacy validation remains
 * compatible.
 */
@SupportedAnnotationTypes(
    {
        "me.blueslime.meteor.storage.interfaces.StorageEntity",
        "me.blueslime.meteor.storage.interfaces.StorageAdapter",
        "me.blueslime.meteor.storage.interfaces.StorageCodecModel",
        "me.blueslime.meteor.storage.interfaces.StorageIdentifier",
        "me.blueslime.meteor.storage.interfaces.StorageExtraIdentifier",
        "me.blueslime.meteor.storage.interfaces.StorageKey",
        "me.blueslime.meteor.storage.interfaces.StorageIgnore",
        "me.blueslime.meteor.storage.interfaces.StorageConstructor"
    }
)
public final class StorageModelProcessor extends AbstractProcessor {
    @Override
    public SourceVersion getSupportedSourceVersion() {
        return SourceVersion.RELEASE_25;
    }

    @Override
    public boolean process(Set<? extends TypeElement> annotations, RoundEnvironment round) {
        if (round.processingOver()) {
            return false;
        }
        var marker = processingEnv.getElementUtils().getTypeElement(StorageObject.class.getName());
        if (marker == null) {
            return false;
        }
        for (Element root : round.getRootElements()) {
            visit(root, marker);
        }
        return false; // Do not claim annotations. Other independent processors can coexist.
    }

    private void visit(Element element, TypeElement marker) {
        if (!(element instanceof TypeElement type)) {
            return;
        }
        boolean optedIn = type.getAnnotation(StorageEntity.class) != null;
        boolean storageObject = processingEnv.getTypeUtils().isAssignable(type.asType(), marker.asType());
        var codecModel = type.getAnnotation(StorageCodecModel.class);
        if (codecModel != null) {
            if (!storageObject) {
                report(type, true, "@StorageCodecModel requires implements StorageObject");
            } else {
                new StorageCompanionGenerator(processingEnv).generate(type, codecModel);
            }
        }
        if (optedIn && !storageObject) {
            report(type, true, "@StorageEntity requires implements StorageObject");
        } else if (storageObject
            && (type.getKind() == ElementKind.CLASS || type.getKind() == ElementKind.RECORD)) {
            validate(type, optedIn);
        }
        for (Element nested : type.getEnclosedElements()) {
            if (nested instanceof TypeElement) {
                visit(nested, marker);
            }
        }
    }

    private void validate(TypeElement type, boolean strict) {
        if (strict
            && (type.getKind() != ElementKind.CLASS
                || type.getNestingKind() != NestingKind.TOP_LEVEL
                || type.getModifiers().contains(Modifier.ABSTRACT))) {
            report(
                type,
                true,
                "@StorageEntity currently supports concrete top-level mutable classes only"
            );
            return;
        }
        if (strict && !type.getSuperclass().toString().equals("java.lang.Object")) {
            report(
                type,
                true,
                "@StorageEntity v0 does not generate inherited accessors; use a plain StorageObject"
            );
        }

        var fields = type.getKind() == ElementKind.RECORD
            ? type.getRecordComponents()
            : type.getEnclosedElements().stream()
                .filter(e -> e.getKind() == ElementKind.FIELD)
                .toList();
        var keys = new HashSet<String>();
        int identifiers = 0;
        for (Element field : fields) {
            boolean id = field.getAnnotation(StorageIdentifier.class) != null;
            boolean extraId = field.getAnnotation(StorageExtraIdentifier.class) != null;
            StorageKey metadata = field.getAnnotation(StorageKey.class);
            boolean ignored = field.getAnnotation(StorageIgnore.class) != null
                || field.getModifiers().contains(Modifier.TRANSIENT);
            boolean isStatic = field.getModifiers().contains(Modifier.STATIC);
            if (ignored || isStatic) {
                if (id || extraId || metadata != null) {
                    report(
                        field,
                        strict,
                        "Ignored/static storage member cannot also declare storage identity or a key"
                    );
                }
                continue;
            }
            if (id) {
                identifiers++;
            }
            if (id
                && metadata != null
                && !metadata.key().isEmpty()
                && !metadata.key().equals("_id")) {
                report(
                    field,
                    strict,
                    "@StorageIdentifier maps to _id; a different @StorageKey conflicts with it"
                );
            }
            String key = id
                ? "_id"
                : metadata == null || metadata.key().isEmpty()
                    ? field.getSimpleName().toString()
                    : metadata.key();
            if (!keys.add(key)) {
                report(field, strict, "Duplicate persistent key: " + key);
            }
            if (metadata != null
                && !metadata.defaultValue().isEmpty()
                && field.asType().getKind() == TypeKind.BOOLEAN
                && !Set.of("true", "false").contains(metadata.defaultValue())) {
                report(field, strict, "Boolean storage default must be true or false");
            }
        }
        if (identifiers > 1) {
            report(
                type,
                strict,
                "Multiple @StorageIdentifier members; use @StorageExtraIdentifier for aliases"
            );
        }
        if (strict && identifiers == 0) {
            report(type, true, "@StorageEntity currently requires one @StorageIdentifier");
        }
        var constructors = type.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.CONSTRUCTOR)
            .map(ExecutableElement.class::cast)
            .toList();
        long annotated = constructors.stream()
            .filter(c -> c.getAnnotation(StorageConstructor.class) != null)
            .count();
        if (annotated > 1) {
            report(type, strict, "Multiple @StorageConstructor constructors");
        }
        if (strict
            && annotated == 0
            && constructors.stream()
                .noneMatch(
                    c -> c.getParameters().isEmpty()
                        && c.getModifiers().contains(Modifier.PUBLIC)
                )) {
            report(
                type,
                true,
                "Use a public no-argument constructor (implicit is fine) or @StorageConstructor"
            );
        }
        if (strict) {
            StorageEntity options = type.getAnnotation(StorageEntity.class);
            var persisted = fields.stream()
                .filter(
                    f -> !f.getModifiers().contains(Modifier.STATIC)
                        && f.getAnnotation(StorageIgnore.class) == null
                        && !f.getModifiers()
                            .contains(Modifier.TRANSIENT)
                )
                .toList();
            if (options.noArgsConstructor()
                && constructors.stream()
                    .noneMatch(
                        c -> c.getParameters().isEmpty()
                            && c.getModifiers()
                                .contains(Modifier.PUBLIC)
                    )) {
                report(
                    type,
                    true,
                    "Requested public noArgsConstructor was not generated; enable -Xplugin:MeteorStorage"
                );
            }
            var fullConstructor = constructors.stream().filter(c -> matches(c, persisted)).findFirst();
            if ((options.autoConstructor() || options.builder()) && fullConstructor.isEmpty()) {
                report(
                    type,
                    true,
                    "Missing full persistent-field constructor; enable -Xplugin:MeteorStorage"
                );
            }
            if (options.autoConstructor()
                && fullConstructor.isPresent()
                && !fullConstructor.get().getModifiers().contains(Modifier.PUBLIC)) {
                report(
                    fullConstructor.get(),
                    true,
                    "autoConstructor requires the matching full constructor to be public"
                );
            }
            if (annotated == 1
                && constructors.stream()
                    .anyMatch(
                        c -> c.getAnnotation(StorageConstructor.class) != null
                            && !c.getModifiers()
                                .contains(Modifier.PUBLIC)
                    )) {
                report(type, true, "@StorageConstructor must be public for the legacy mapper");
            }
            if (options.builder()) {
                validateBuilder(type, persisted);
            }
            var methods = new HashSet<String>();
            for (var member : type.getEnclosedElements()) {
                if (member.getKind() == ElementKind.METHOD) {
                    var method = (ExecutableElement) member;
                    methods.add(method.getSimpleName() + "/" + method.getParameters().size());
                }
            }
            for (var field : fields) {
                if (field.getModifiers().contains(Modifier.STATIC)) {
                    continue;
                }
                String name = field.getSimpleName().toString();
                boolean bool = field.asType().getKind() == TypeKind.BOOLEAN;
                String property = bool
                    && name.startsWith("is")
                    && name.length() > 2
                    && Character.isUpperCase(name.charAt(2))
                        ? name.substring(2)
                        : name;
                String suffix = Character.toUpperCase(property.charAt(0)) + property.substring(1);
                String getter = (bool ? "is" : "get") + suffix;
                if (options.getters() && !methods.contains(getter + "/0")) {
                    report(
                        field,
                        true,
                        "Missing "
                            + getter
                            + "(): enable -Xplugin:MeteorStorage and import @StorageEntity explicitly"
                    );
                }
                if (options.setters()
                    && !field.getModifiers().contains(Modifier.FINAL)
                    && field.getAnnotation(StorageIdentifier.class) == null
                    && !methods.contains("set" + suffix + "/1")) {
                    report(
                        field,
                        true,
                        "Missing set" + suffix + "(): enable -Xplugin:MeteorStorage"
                    );
                }
            }
        }
        if (strict
            && annotated == 0
            && fields.stream()
                .anyMatch(
                    f -> f.getModifiers().contains(Modifier.FINAL)
                        && !f.getModifiers().contains(Modifier.STATIC)
                        && !f.getModifiers().contains(Modifier.TRANSIENT)
                        && f.getAnnotation(StorageIgnore.class) == null
                )) {
            report(type, true, "Final persistent field requires an explicit @StorageConstructor");
        }
    }

    private boolean matches(
        ExecutableElement constructor,
        java.util.List<? extends Element> fields
    ) {
        if (constructor.getParameters().size() != fields.size()) {
            return false;
        }
        for (int i = 0; i < fields.size(); i++) {
            if (!processingEnv
                .getTypeUtils()
                .isSameType(
                    constructor.getParameters().get(i).asType(),
                    fields.get(i).asType()
                )) {
                return false;
            }
        }
        return true;
    }

    private void validateBuilder(TypeElement type, java.util.List<? extends Element> fields) {
        if (!type.getTypeParameters().isEmpty()) {
            report(type, true, "Generated builder does not yet support generic entity classes");
            return;
        }
        var nested = type.getEnclosedElements().stream()
            .filter(
                e -> e.getKind() == ElementKind.CLASS
                    && e.getSimpleName().contentEquals("Builder")
            )
            .map(TypeElement.class::cast)
            .findFirst();
        if (nested.isEmpty()) {
            report(type, true, "Missing nested Builder; enable -Xplugin:MeteorStorage");
            return;
        }
        var builder = nested.get();
        var types = processingEnv.getTypeUtils();
        if (!builder.getModifiers().containsAll(Set.of(Modifier.PUBLIC, Modifier.STATIC))) {
            report(builder, true, "Builder must be public static");
        }
        boolean factory = type.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.METHOD)
            .map(ExecutableElement.class::cast)
            .anyMatch(
                m -> m.getSimpleName().contentEquals("builder")
                    && m.getParameters().isEmpty()
                    && m.getModifiers()
                        .containsAll(
                            Set.of(
                                Modifier.PUBLIC,
                                Modifier.STATIC
                            )
                        )
                    && types.isSameType(
                        m.getReturnType(),
                        builder.asType()
                    )
            );
        if (!factory) {
            report(type, true, "Missing public static builder() returning Builder");
        }
        var methods = builder.getEnclosedElements().stream()
            .filter(e -> e.getKind() == ElementKind.METHOD)
            .map(ExecutableElement.class::cast)
            .toList();
        boolean build = methods.stream()
            .anyMatch(
                m -> m.getSimpleName().contentEquals("build")
                    && m.getParameters().isEmpty()
                    && m.getModifiers().contains(Modifier.PUBLIC)
                    && types.isSameType(
                        m.getReturnType(),
                        type.asType()
                    )
            );
        if (!build) {
            report(builder, true, "Missing public build() returning entity");
        }
        for (Element field : fields) {
            boolean setter = methods.stream()
                .anyMatch(
                    m -> m.getSimpleName().contentEquals(field.getSimpleName())
                        && m.getParameters().size() == 1
                        && m.getModifiers().contains(Modifier.PUBLIC)
                        && types.isSameType(
                            m.getParameters().getFirst().asType(),
                            field.asType()
                        )
                        && types.isSameType(
                            m.getReturnType(),
                            builder.asType()
                        )
                );
            if (!setter) {
                report(field, true, "Missing typed builder method: " + field.getSimpleName());
            }
        }
    }

    private void report(Element element, boolean strict, String message) {
        processingEnv
            .getMessager()
            .printMessage(
                strict ? Diagnostic.Kind.ERROR : Diagnostic.Kind.WARNING,
                message,
                element
            );
    }
}
