package me.blueslime.meteor.ide.intellij;

import com.intellij.psi.*;
import com.intellij.psi.augment.PsiAugmentProvider;
import com.intellij.psi.impl.light.LightMethodBuilder;
import com.intellij.psi.impl.light.LightPsiClassBuilder;
import com.intellij.psi.impl.source.PsiExtensibleClass;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiModificationTracker;
import me.blueslime.meteor.storage.javac.model.StorageGeneration.Field;
import me.blueslime.meteor.storage.javac.model.StorageGeneration.Options;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.*;

/** PSI counterpart to the opt-in storage-javac generator. No compilation is needed. */
public final class StorageAugmentProvider extends PsiAugmentProvider {
    private static final String PREFIX = "me.blueslime.meteor.storage.interfaces.";
    private final ThreadLocal<Set<PsiClass>> active = ThreadLocal
        .withInitial(() -> Collections.newSetFromMap(new IdentityHashMap<>()));

    private record Member(
        PsiField field,
        Field shape
    ) {}

    private record Generated(
        List<PsiMethod> methods,
        @Nullable PsiClass builder
    ) {}

    @Override
    protected <T extends PsiElement> @NotNull List<T> getAugments(
        @NotNull PsiElement element,
        @NotNull Class<T> type,
        @Nullable String nameHint
    ) {
        if ((type != PsiMethod.class && type != PsiClass.class)
            || !(element instanceof PsiExtensibleClass owner)
            || owner.getName() == null
            || !(owner.getParent() instanceof PsiJavaFile)
            || owner.isEnum()
            || owner.isInterface()
            || owner.isRecord()
            || owner.hasModifierProperty(PsiModifier.ABSTRACT)) {
            return List.of();
        }
        Set<PsiClass> guard = active.get();
        if (!guard.add(owner)) {
            return List.of();
        }
        try {
            var annotation = explicitMarker(owner);
            if (annotation == null) {
                return List.of();
            }
            Generated members = CachedValuesManager.getCachedValue(
                owner,
                () -> CachedValueProvider.Result.create(
                    generate(owner, options(annotation)),
                    PsiModificationTracker.MODIFICATION_COUNT
                )
            );
            if (type == PsiClass.class) {
                return members.builder() != null && (nameHint == null || nameHint.equals("Builder"))
                    ? List.of(type.cast(members.builder()))
                    : List.of();
            }
            return members.methods().stream()
                .filter(m -> nameHint == null || nameHint.equals(m.getName()))
                .map(type::cast)
                .toList();
        } finally {
            guard.remove(owner);
            if (guard.isEmpty()) {
                active.remove();
            }
        }
    }

    private static @Nullable PsiAnnotation explicitMarker(PsiClass owner) {
        var modifiers = owner.getModifierList();
        if (modifiers == null) {
            return null;
        }
        var marker = modifiers.findAnnotation(PREFIX + "StorageEntity");
        if (marker == null) {
            return null;
        }
        var reference = marker.getNameReferenceElement();
        if (reference != null && reference.getText().equals(PREFIX + "StorageEntity")) {
            return marker;
        }
        var file = (PsiJavaFile) owner.getContainingFile();
        if ((file.getPackageName() + ".").equals(PREFIX)) {
            return marker;
        }
        var imports = file.getImportList();
        if (imports != null) {
            for (var statement : imports.getImportStatements()) {
                if (!statement.isOnDemand()
                    && (PREFIX + "StorageEntity").equals(statement.getQualifiedName())) {
                    return marker;
                }
            }
        }
        return null;
    }

    private static Options options(PsiAnnotation annotation) {
        var result = Options.defaults();
        for (var pair : annotation.getParameterList().getAttributes()) {
            if (pair.getValue() instanceof PsiLiteralExpression literal
                && literal.getValue() instanceof Boolean value
                && pair.getName() != null) {
                result = result.with(pair.getName(), value);
            }
        }
        return result;
    }

    private static boolean matches(PsiMethod constructor, List<Member> persistent) {
        if (!constructor.isConstructor()) {
            return false;
        }
        var parameters = constructor.getParameterList().getParameters();
        if (parameters.length != persistent.size()) {
            return false;
        }
        for (int i = 0; i < parameters.length; i++) {
            if (!parameters[i].getType().equals(persistent.get(i).field.getType())) {
                return false;
            }
        }
        return true;
    }

    private static Generated generate(PsiExtensibleClass owner, Options options) {
        var signatures = new HashSet<String>();
        var ownMethods = owner.getOwnMethods();
        var fields = new ArrayList<Member>();
        for (var m : ownMethods) {
            if (!m.isConstructor()) {
                signatures.add(m.getName() + "/" + m.getParameterList().getParametersCount());
            }
        }
        for (var field : owner.getOwnFields()) {
            boolean identifier = field.getModifierList() != null
                && field.getModifierList().findAnnotation(PREFIX + "StorageIdentifier") != null;
            boolean ignored = field.getModifierList() != null
                && field.getModifierList().findAnnotation(PREFIX + "StorageIgnore") != null;
            fields.add(
                new Member(
                    field,
                    new Field(
                        field.getName(),
                        PsiTypes.booleanType().equals(field.getType()),
                        field.hasModifierProperty(PsiModifier.STATIC),
                        field.hasModifierProperty(PsiModifier.FINAL),
                        field.hasInitializer(),
                        ignored || field.hasModifierProperty(PsiModifier.TRANSIENT),
                        identifier
                    )
                )
            );
        }
        var result = new ArrayList<PsiMethod>();
        for (var member : fields) {
            var field = member.field;
            var shape = member.shape;
            if (shape.getter(options) && signatures.add(shape.getterName() + "/0")) {
                result.add(
                    method(owner, field, shape.getterName())
                        .setMethodReturnType(field.getType())
                );
            }
            if (shape.setter(options) && signatures.add(shape.setterName() + "/1")) {
                result.add(
                    method(owner, field, shape.setterName())
                        .setMethodReturnType(PsiTypes.voidType())
                        .addParameter("value", field.getType())
                );
            }
        }
        var persistent = fields.stream().filter(m -> m.shape.persistent()).toList();
        boolean suitable = persistent.stream().noneMatch(f -> f.shape.finalField() && f.shape.initialized())
            && fields.stream()
                .noneMatch(f -> f.shape.ignored() && f.shape.blankFinal());
        var full = ownMethods.stream().filter(m -> matches(m, persistent)).findFirst();
        boolean fullAvailable = suitable && (full.isPresent() || options.autoConstructor());
        if (suitable && options.autoConstructor() && full.isEmpty()) {
            var constructor = method(owner, owner, owner.getName()).setConstructor(true);
            persistent.forEach(m -> constructor.addParameter(m.field.getName(), m.field.getType()));
            result.add(constructor);
        }
        if (options.noArgsConstructor()
            && ownMethods.stream()
                .noneMatch(m -> m.isConstructor() && m.getParameterList().isEmpty())
            && fields.stream().noneMatch(m -> m.shape.blankFinal())
            && !(options.autoConstructor() && persistent.isEmpty())) {
            result.add(method(owner, owner, owner.getName()).setConstructor(true));
        }
        PsiClass builder = null;
        boolean matchingNames = full.isEmpty()
            || Arrays.stream(full.get().getParameterList().getParameters())
                .map(PsiParameter::getName)
                .toList()
                .equals(persistent.stream().map(m -> m.shape.name()).toList());
        if (options.builder()
            && fullAvailable
            && matchingNames
            && owner.getTypeParameters().length == 0
            && !signatures.contains("builder/0")
            && owner.getOwnInnerClasses().stream()
                .noneMatch(c -> "Builder".equals(c.getName()))) {
            var b = new BuilderClass(owner);
            var factory = JavaPsiFacade.getElementFactory(owner.getProject());
            PsiClassType builderType = factory.createType(b);
            for (var member : persistent) {
                b.addMethod(
                    method(b, member.field, member.shape.name())
                        .setMethodReturnType(builderType)
                        .addParameter("value", member.field.getType())
                );
            }
            b.addMethod(method(b, owner, "build").setMethodReturnType(factory.createType(owner)));
            b.addMethod(
                new LightMethodBuilder(owner.getManager(), "Builder")
                    .setContainingClass(b)
                    .setConstructor(true)
                    .addModifier(PsiModifier.PRIVATE)
            );
            result.add(
                method(owner, owner, "builder")
                    .addModifier(PsiModifier.STATIC)
                    .setMethodReturnType(builderType)
            );
            builder = b;
        }
        return new Generated(List.copyOf(result), builder);
    }

    private static LightMethodBuilder method(PsiClass owner, PsiElement source, String name) {
        var m = new LightMethodBuilder(owner.getManager(), name)
            .setContainingClass(owner)
            .addModifier(PsiModifier.PUBLIC);
        m.setNavigationElement(source);
        return m;
    }

    static boolean isGeneratedBuilder(@Nullable PsiClass type) {
        return type instanceof BuilderClass;
    }

    private static final class BuilderClass extends LightPsiClassBuilder {
        private final PsiClass entity;

        BuilderClass(PsiClass entity) {
            super(entity, "Builder");
            this.entity = entity;
            setContainingClass(entity);
            setScope(entity.getScope());
            getModifierList().addModifier(PsiModifier.PUBLIC);
            getModifierList().addModifier(PsiModifier.STATIC);
            getModifierList().addModifier(PsiModifier.FINAL);
            setNavigationElement(entity);
        }

        @Override
        public PsiElement getParent() {
            return entity;
        }

        @Override
        public PsiFile getContainingFile() {
            return entity.getContainingFile();
        }

        @Override
        public String getQualifiedName() {
            return entity.getQualifiedName() == null
                ? null
                : entity.getQualifiedName() + ".Builder";
        }
    }
}
