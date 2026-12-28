package me.blueslime.meteor.ide.intellij;

import com.intellij.psi.PsiClass;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.JavaPsiFacade;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.testFramework.LightProjectDescriptor;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase;
import java.util.Arrays;
import java.util.List;

/** Acceptance test: IDE PSI only, not compiled entity classes. */
public final class StorageCompletionTest extends LightJavaCodeInsightFixtureTestCase {
    private static final LightProjectDescriptor JAVA25_REAL_SDK = new ProjectDescriptor(LanguageLevel.JDK_25, false) {
        @Override
        public Sdk getSdk() {
            return JavaSdk.getInstance()
                .createJdk("Meteor Java 25", System.getProperty("java.home"), false);
        }
    };

    @Override
    protected LightProjectDescriptor getProjectDescriptor() {
        return JAVA25_REAL_SDK;
    }

    @Override
    protected void setUp() throws Exception {
        super.setUp();
        myFixture.addClass(
            """
                package me.blueslime.meteor.storage.interfaces;
                public @interface StorageEntity {
                    boolean getters() default true;
                    boolean setters() default true;
                    boolean autoConstructor() default false;
                    boolean noArgsConstructor() default false;
                    boolean builder() default false;
                }
                """
        );
        myFixture.addClass(
            "package me.blueslime.meteor.storage.interfaces; public @interface StorageIdentifier {}"
        );
        myFixture.addClass(
            "package me.blueslime.meteor.storage.interfaces; public @interface StorageIgnore {}"
        );
    }

    private PsiClass player(String settings) {
        return myFixture.addClass(
            """
                package demo;
                import me.blueslime.meteor.storage.interfaces.StorageEntity;
                import me.blueslime.meteor.storage.interfaces.StorageIdentifier;
                import me.blueslime.meteor.storage.interfaces.StorageIgnore;
                @StorageEntity%s public class Player {
                    @StorageIdentifier private String username;
                    private String rank = "player";
                    private boolean online;
                    private static int shared;
                    @StorageIgnore private final int fixed = 1;
                    public Player(String username) { this.username = username; }
                }
                """
                .formatted(settings)
        );
    }

    public void testAccessorsBeforeCompile() {
        player("");
        myFixture.configureByText(
            "Consumer.java",
            """
                import demo.Player;
                class Consumer {
                    void test(Player p) { p.<caret> }
                }
                """
        );
        myFixture.completeBasic();
        List<String> suggestions = myFixture.getLookupElementStrings();
        assertNotNull(suggestions);
        assertTrue(
            suggestions.toString(),
            suggestions.containsAll(
                List.of(
                    "getUsername",
                    "getRank",
                    "setRank",
                    "isOnline",
                    "setOnline",
                    "getFixed"
                )
            )
        );
        assertFalse(suggestions.contains("setUsername"));
        assertFalse(suggestions.contains("setFixed"));
        assertFalse(suggestions.contains("getShared"));
    }

    public void testConstructorAndBuilderBeforeCompile() {
        PsiClass p = player("(autoConstructor=true, noArgsConstructor=true, builder=true)");
        assertEquals(
            List.of(0, 1, 3),
            Arrays.stream(p.getConstructors())
                .map(m -> m.getParameterList().getParametersCount())
                .sorted()
                .toList()
        );
        PsiClass builder = p.findInnerClassByName("Builder", false);
        assertNotNull(builder);
        assertEquals("demo.Player.Builder", builder.getQualifiedName());
        assertNotNull(
            JavaPsiFacade.getInstance(getProject())
                .findClass(
                    "demo.Player.Builder",
                    GlobalSearchScope.allScope(getProject())
                )
        );
        PsiMethod factory = p.findMethodsByName("builder", false)[0];
        assertEquals("demo.Player.Builder", factory.getReturnType().getCanonicalText());
        assertEquals(
            "demo.Player",
            builder.findMethodsByName("build", false)[0].getReturnType().getCanonicalText()
        );
        assertEquals(0, builder.findMethodsByName("fixed", false).length);
        myFixture.configureByText(
            "Consumer.java",
            """
                import demo.Player;
                class Consumer {
                    void test() { Player.builder().username("test").<caret> }
                }
                """
        );
        myFixture.completeBasic();
        List<String> suggestions = myFixture.getLookupElementStrings();
        assertNotNull(suggestions);
        assertTrue(
            suggestions.toString(),
            suggestions.containsAll(List.of("username", "rank", "online", "build"))
        );
        assertFalse(suggestions.contains("fixed"));
        assertFalse(suggestions.contains("shared"));
    }

    public void testValidConsumerHighlightsWithoutCompilation() {
        player("(autoConstructor=true, noArgsConstructor=true, builder=true)");
        myFixture.configureByText(
            "Consumer.java",
            """
                import demo.Player;
                class Consumer {
                    Player one = new Player("one");
                    Player all = new Player("all", "vip", true);
                    Player empty = new Player();
                    Player built = Player.builder().username("builder").online(true).build();
                    Player.Builder explicit = Player.builder();
                    String rank = built.getRank();
                }
                """
        );
        myFixture.checkHighlighting(false, false, false);
    }

    public void testDisabledOptions() {
        PsiClass p = player("(getters=false, setters=false)");
        assertEquals(0, p.findMethodsByName("getRank", false).length);
        assertEquals(0, p.findMethodsByName("setRank", false).length);
        assertEquals(1, p.getConstructors().length);
        assertNull(p.findInnerClassByName("Builder", false));
    }
}
