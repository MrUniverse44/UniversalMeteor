package me.blueslime.meteor.ide.intellij;

import com.intellij.openapi.project.Project;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiElementFinder;
import com.intellij.psi.search.GlobalSearchScope;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;

/** Exposes synthetic nested builders to qualified-name resolution and type accessibility checks. */
public final class StorageBuilderFinder extends PsiElementFinder {
    private final Project project;

    public StorageBuilderFinder(Project project) {
        this.project = project;
    }

    @Override
    public @Nullable PsiClass findClass(
        @NotNull String qualifiedName,
        @NotNull GlobalSearchScope scope
    ) {
        var classes = findClasses(qualifiedName, scope);
        return classes.length == 0 ? null : classes[0];
    }

    @Override
    public PsiClass @NotNull [] findClasses(
        @NotNull String qualifiedName,
        @NotNull GlobalSearchScope scope
    ) {
        if (!qualifiedName.endsWith(".Builder")) {
            return PsiClass.EMPTY_ARRAY;
        }
        String ownerName = qualifiedName.substring(0, qualifiedName.length() - ".Builder".length());
        var result = new ArrayList<PsiClass>();
        for (PsiClass owner : JavaPsiFacade.getInstance(project).findClasses(ownerName, scope)) {
            // The owner's name is shorter. Nested or unrelated manual builders are not contributed
            // here.
            PsiClass builder = owner.findInnerClassByName("Builder", false);
            if (StorageAugmentProvider.isGeneratedBuilder(builder)) {
                result.add(builder);
            }
        }
        return result.toArray(PsiClass.EMPTY_ARRAY);
    }
}
