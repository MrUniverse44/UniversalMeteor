package me.blueslime.meteor.ide.intellij;

import com.intellij.codeInspection.*;
import com.intellij.psi.*;
import com.intellij.psi.util.TypeConversionUtil;
import me.blueslime.meteor.container.processor.model.MemberRules;
import org.jetbrains.annotations.NotNull;

import java.util.*;

/** Immediate local declaration diagnostics, using the same signature rules as JSR 269. */
public final class ContainerDeclarationInspection extends AbstractBaseJavaLocalInspectionTool {
    static final String IMPLEMENT = "me.blueslime.meteor.implementation.data.Implement";
    static final String REGISTER = "me.blueslime.meteor.implementation.data.Register";
    static final String COMPONENT = "me.blueslime.meteor.container.api.ServiceComponent";

    @Override
    public @NotNull PsiElementVisitor buildVisitor(
        @NotNull ProblemsHolder holder,
        boolean onTheFly
    ) {
        return new JavaElementVisitor() {
            @Override
            public void visitAnnotation(@NotNull PsiAnnotation annotation) {
                String name = annotation.getQualifiedName();
                if (!IMPLEMENT.equals(name) && !REGISTER.equals(name) && !COMPONENT.equals(name)) {
                    return;
                }
                if (!(annotation.getParent() instanceof PsiModifierList list)) {
                    return;
                }
                var owner = list.getParent();
                if (COMPONENT.equals(name)) {
                    if (owner instanceof PsiClass clazz
                        && (clazz.isInterface()
                            || clazz.isEnum()
                            || clazz.isAnnotationType()
                            || clazz.hasModifierProperty(PsiModifier.ABSTRACT))) {
                        holder.registerProblem(
                            annotation,
                            "@ServiceComponent requires a concrete class or record"
                        );
                    }
                    return;
                }
                if (owner instanceof PsiField field) {
                    if (IMPLEMENT.equals(name)) {
                        report(
                            annotation,
                            MemberRules.injectedField(
                                field.hasModifierProperty(PsiModifier.STATIC),
                                field.hasModifierProperty(PsiModifier.FINAL)
                            )
                        );
                    }
                    report(annotation, MemberRules.serviceType(invalidType(field.getType())));
                } else if (owner instanceof PsiMethod method) {
                    int parameters = method.getParameterList().getParametersCount();
                    if (IMPLEMENT.equals(name)) {
                        if (!method.isConstructor()) {
                            report(
                                annotation,
                                MemberRules.injectedMethod(
                                    method.hasModifierProperty(PsiModifier.STATIC),
                                    PsiTypes.voidType().equals(method.getReturnType())
                                )
                            );
                        }
                        String identifier = identifier(annotation);
                        if (identifier != null) {
                            report(annotation, MemberRules.identifierArity(identifier, parameters));
                        }
                    } else {
                        report(
                            annotation,
                            MemberRules.registeredMethod(
                                invalidType(method.getReturnType()),
                                parameters
                            )
                        );
                    }
                } else if (owner instanceof PsiParameter parameter && IMPLEMENT.equals(name)) {
                    report(annotation, MemberRules.serviceType(invalidType(parameter.getType())));
                }
            }

            @Override
            public void visitClass(@NotNull PsiClass clazz) {
                int explicit = 0, parameterAnnotated = 0;
                for (var ctor : clazz.getConstructors()) {
                    if (ctor.hasAnnotation(IMPLEMENT)) {
                        explicit++;
                    }
                    var params = ctor.getParameterList().getParameters();
                    if (params.length > 0
                        && Arrays.stream(params).allMatch(p -> p.hasAnnotation(IMPLEMENT))) {
                        parameterAnnotated++;
                    }
                }
                var anchor = clazz.getNameIdentifier();
                if (anchor != null) {
                    report(anchor, MemberRules.constructorAmbiguity(explicit, parameterAnnotated));
                }

                // Local exact erased type + identifier duplicates. The runtime checks inherited
                // bindings.
                var exported = new HashSet<String>();
                for (var field : clazz.getFields()) {
                    duplicate(field, field.getType(), exported);
                }
                for (var method : clazz.getMethods()) {
                    if (method.getParameterList().isEmpty()
                        && !invalidType(method.getReturnType())) {
                        duplicate(method, method.getReturnType(), exported);
                    }
                }
            }

            private void duplicate(
                PsiModifierListOwner member,
                PsiType type,
                Set<String> exported
            ) {
                var annotation = member.getAnnotation(REGISTER);
                if (annotation == null || invalidType(type)) {
                    return;
                }
                String id = identifier(annotation);
                if (id == null) {
                    return;
                }
                var erased = TypeConversionUtil.erasure(type);
                if (erased instanceof PsiClassType ct && ct.resolve() == null) {
                    return;
                }
                String key = erased.getCanonicalText() + "\0" + id;
                if (!exported.add(key)) {
                    holder.registerProblem(
                        annotation,
                        "Duplicate @Register binding: "
                            + erased.getCanonicalText()
                            + " ["
                            + id
                            + "]"
                    );
                }
            }

            private void report(PsiElement target, String message) {
                if (message != null) {
                    holder.registerProblem(target, message);
                }
            }
        };
    }

    private static boolean invalidType(PsiType type) {
        return type == null
            || PsiTypes.voidType().equals(type)
            || type.getCanonicalText().equals("java.lang.Void");
    }

    private static String identifier(PsiAnnotation annotation) {
        var value = annotation.findAttributeValue("identifier");
        if (value == null) {
            return "";
        }
        Object constant = JavaPsiFacade.getInstance(annotation.getProject())
            .getConstantEvaluationHelper()
            .computeConstantExpression(value);
        return constant instanceof String text ? text : null;
    }
}
