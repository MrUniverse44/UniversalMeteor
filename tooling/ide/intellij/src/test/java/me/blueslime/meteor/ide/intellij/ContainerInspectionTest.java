package me.blueslime.meteor.ide.intellij;

import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import java.util.List;
import java.util.Objects;

public final class ContainerInspectionTest extends LightJavaCodeInsightFixtureTestCase {
    private static final LightProjectDescriptor JAVA25 = new ProjectDescriptor(LanguageLevel.JDK_25, false) {
        @Override
        public Sdk getSdk() {
            return JavaSdk.getInstance()
                .createJdk("Meteor Java 25", System.getProperty("java.home"), false);
        }
    };

    @Override
    protected LightProjectDescriptor getProjectDescriptor() {
        return JAVA25;
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        myFixture.addClass(
            """
                package me.blueslime.meteor.implementation.data;
                import java.lang.annotation.*;
                @Target({ElementType.METHOD,ElementType.FIELD,ElementType.CONSTRUCTOR,ElementType.PARAMETER})
                public @interface Implement { String identifier() default ""; }
                """
        );
        myFixture.addClass(
            """
                package me.blueslime.meteor.implementation.data;
                import java.lang.annotation.*;
                @Target({ElementType.METHOD,ElementType.FIELD})
                public @interface Register { String identifier() default ""; }
                """
        );
        myFixture.addClass(
            """
                package me.blueslime.meteor.container.api;
                public @interface ServiceComponent {}
                """
        );
        myFixture.enableInspections(new ContainerDeclarationInspection());
    }

    private List<String> inspect(String body) {
        myFixture.configureByText(
            "Main.java",
            """
                import me.blueslime.meteor.implementation.data.*;
                import me.blueslime.meteor.container.api.*;
                """
                + body
        );
        return myFixture.doHighlighting().stream()
            .map(info -> info.getDescription())
            .filter(Objects::nonNull)
            .toList();
    }

    private void has(List<String> messages, String part) {
        assertTrue(messages.toString(), messages.stream().anyMatch(m -> m.contains(part)));
    }

    public void testInvalidDeclarationsBeforeCompilation() {
        var messages = inspect(
            """
                @ServiceComponent abstract class Main {
                    @Implement static String shared;
                    @Implement final String constant="";
                    @Implement String incorrect(){return "";}
                    @Implement(identifier="named") void arity(String a,String b){}
                    @Register void bad(){}
                    @Register Void none;
                }
                """
        );
        has(messages, "requires a concrete class");
        has(messages, "non-static, non-final");
        has(messages, "instance void");
        has(messages, "exactly one parameter");
        has(messages, "no-argument, non-void");
        has(messages, "Void is not a service contract");
    }

    public void testDuplicateErasedBindingAndAmbiguousConstructors() {
        var messages = inspect(
            """
                class Main {
                    @Implement Main(String one){}
                    @Implement Main(int two){}
                    @Register(identifier="players") java.util.List<String> a;
                    @Register(identifier="players") java.util.List<Integer> b;
                }
                """
        );
        has(messages, "Multiple @Implement constructors");
        has(messages, "Duplicate @Register binding");
    }

    public void testPrivateFallbackAndNamedBindingsAreValid() {
        var messages = inspect(
            """
                @ServiceComponent class Main {
                    @Implement(identifier="one") private String in;
                    @Register(identifier="two") String a;
                    @Register(identifier="three") String b;
                    @Implement private Main(@Implement(identifier="id") String s){}
                    @Implement private void init(@Implement(identifier="id") int value){}
                    @Register static int count(){return 1;}
                }
                """
        );
        assertFalse(
            messages.toString(),
            messages.stream()
                .anyMatch(
                    m -> m.contains("@Implement")
                        || m.contains("@Register")
                        || m.contains("@ServiceComponent")
                )
        );
    }

    public void testDoesNotTreatForeignAnnotationAsMeteor() {
        myFixture.addClass("package other; public @interface Implement {}");
        myFixture.configureByText(
            "Foreign.java",
            "class Foreign { @other.Implement static final int VALUE=1; }"
        );
        var messages = myFixture.doHighlighting().stream()
            .map(info -> info.getDescription())
            .filter(Objects::nonNull)
            .toList();
        assertFalse(
            messages.toString(),
            messages.stream().anyMatch(m -> m.contains("@Implement requires"))
        );
    }
}
