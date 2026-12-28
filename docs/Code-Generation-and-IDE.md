# Code generation and IDE integration

Meteor supports portable standard annotation processors and optional Java 25 compiler AST tools. These operate at **compile time**, never by loading a compiler into a production application.

## Portable processors

| Processor artifact | Source contract | Generated result |
| --- | --- | --- |
| container-processor | @ServiceComponent, @Implement, @Register | Typed service companion from accessible declarations; cached reflective fallback for unsupported phases |
| storage-processor | @StorageCodecModel, Storage annotations | Typed StorageCodec companion and validation |
| extensions-processor | @MeteorExtension and requirements | Deterministic META-INF/meteor/extensions.properties |
| commands-processor | @Command and annotated executors | Compile diagnostics and direct invoker companion for accessible supported methods |

Add only processors relevant to the consumer. For example, with a previously imported BOM:

```xml
<build>
    <plugins>
        <plugin>
            <groupId>org.apache.maven.plugins</groupId>
            <artifactId>maven-compiler-plugin</artifactId>
            <version>3.14.0</version>
            <configuration>
                <release>25</release>
                <proc>full</proc>
                <annotationProcessorPaths>
                    <path>
                        <groupId>me.blueslime.meteor</groupId>
                        <artifactId>storage-processor</artifactId>
                        <version>4.0.0-SNAPSHOT</version>
                    </path>
                </annotationProcessorPaths>
            </configuration>
        </plugin>
    </plugins>
</build>
```

Use `annotationProcessor("me.blueslime.meteor:storage-processor:4.0.0-SNAPSHOT")` in Gradle. Add the source annotation API and runtime codec to ordinary dependencies. Do not add the processor to the runtime classpath. Compile errors intentionally prevent invalid declarations; inspect generated sources under target/generated-sources/annotations when debugging. Full clean builds matter for aggregating metadata such as extension indexes.

## Experimental javac tools

The `future` profile contains `storage-javac` and `container-javac`. Their exact Java 25 compiler internal API is version-bound; they are not required to use Meteor. To build them:

```bash
./mvnw -Pfuture -pl :storage-javac,:container-javac -am clean install
```

`storage-javac` with `-Xplugin:MeteorStorage` optionally transforms explicitly annotated `@StorageEntity` model classes, creating public JavaBean getters/setters, optional no-args and full hydration constructors, and a builder. It preserves existing signatures/bodies, excludes static/transient/ignored persistence fields, and rejects unsafe ambiguous constructor/builder shapes. Use the full example POM at `examples/storage-compiler/maven-consumer/pom.xml` to configure the forked Java 25 compiler, processor path and compiler JVM exports. Example model:

```java
import me.blueslime.meteor.storage.interfaces.*;

@StorageEntity(autoConstructor = true, builder = true)
public class Profile implements StorageObject {
    @StorageIdentifier private String id;
    @StorageKey(defaultValue = "member") private String rank = "member";
}
```

The generated builder needs an explicit primary identity. Literal initializers and supported explicit defaults are respected; complex arbitrary initializers are not executed twice. Generated full constructor signature follows declaration order, so adding/reordering fields can change its ABI. The generated hydration constructor carries the storage metadata; manual constructors remain possible. APT-generated codecs and the AST-generated accessors can coexist.

`container-javac` with `-Xplugin:MeteorContainer` generates a nested service companion for supported explicitly annotated classes to access private members as a JVM nestmate. Unsupported classes retain standard APT or cached reflection. Compile command shape (replace classpath entries with your actual installed JARs):

```bash
javac --release 25 \
  -J--add-exports=jdk.compiler/com.sun.tools.javac.api=ALL-UNNAMED \
  -J--add-exports=jdk.compiler/com.sun.tools.javac.code=ALL-UNNAMED \
  -J--add-exports=jdk.compiler/com.sun.tools.javac.parser=ALL-UNNAMED \
  -J--add-exports=jdk.compiler/com.sun.tools.javac.tree=ALL-UNNAMED \
  -J--add-exports=jdk.compiler/com.sun.tools.javac.util=ALL-UNNAMED \
  -cp container-api.jar \
  -processorpath container-javac.jar:container-api.jar \
  -proc:none -Xplugin:MeteorContainer Component.java
```

Exports above are options for the compiler JVM only. No javac internals are needed at application startup. No runtime class should reference the generated companion by guessing its binary name.

## IntelliJ IDEA

The standalone Gradle project is under `tooling/ide/intellij`, separate from the Java 25 reactor. It provides PSI augmentation/diagnostics for storage models and container declarations. Install the distribution for the exact supported IntelliJ build (2026.1.5.3 / 2026.3.2 build-specific artifacts; verify the target IDE), enable annotation processing and delegate compilation to the configured Maven/Javac toolchain. PSI assistance is not a substitute for a successful actual compile. Plain standard annotation processing requires no IDE AST plugin. See that module's README for build tasks, target build numbers and validation limitations.
