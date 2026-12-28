# Meteor Development Tools — IntelliJ IDEA

Plugin source for the opt-in StorageEntity developer workflow and Container diagnostics. Version 0.4.0 targets two exact IntelliJ IDEA SDK builds: **2026.1.5.3 (261.27258.209)** and **2026.3.2 (263.9005.84)**. Each build produces a separate plugin ZIP pinned to its SDK. The plugin uses Java 25. Do not assume compatibility with other IDE builds, older Java runtimes or non-Java IDE editions.

## Install
1. Install the supplied plugin distribution ZIP **without extracting it**: Settings → Plugins → gear → Install Plugin from Disk. Restart IDEA.
2. If updating the previous preview, uninstall/disable it first; the preview ID was me.blueslime.meteor.intellij; the final ID is me.blueslime.meteor.development to comply with JetBrains plugin-ID rules.
3. Install the Meteor Maven modules with Java 25, then reimport the consumer Maven project with Project SDK 25.
4. Enable annotation processing for the Maven project and delegate IDE build/run to Maven (Settings → Build, Execution, Deployment → Build Tools → Maven → Runner). The editor still sees PSI; Maven invokes the AST compiler. The complete sample POM is under examples/storage-compiler/maven-consumer.
5. Open a fresh StorageEntity source with an explicit marker import; type `SuitPlayerEntity.builder().` or `player.`. Try the short and full constructor, and build using Maven. No compiled entity class is needed for the editor features.

The IDE plugin is never a Minecraft plugin, runtime library or Maven processor. Gradle builds it independently; users of Meteor need not install it if they use Maven from the CLI.

## Build from the repository

Prerequisites: JDK 25, Gradle 9.4.1, supported IntelliJ IDEA installation (not its bin directory). The project includes the same generation-policy Java source as storage-javac and the signature rules from container-processor, but not JCTree or runtime classes.

PowerShell example:

```powershell
cd tooling/ide/intellij
gradle "-PideaHome=C:/Program Files/JetBrains/IntelliJ IDEA 2026.3.2" clean test buildPlugin verifyPluginStructure
```

The plugin's Gradle test framework uses the installed SDK and standard JetBrains test artifacts; an internet connection is required on first run. For offline reproduction, first cache the test dependencies. The build reads the SDK's product-info.json and rejects unlisted product versions or builds. Output for 2026.3.2: build/distributions/Meteor-IntelliJ-0.4.0-263.9005.84.zip. Use the previous SDK path to produce the 261 distribution. The plugin descriptor pins the exact build, intentionally conservative.

## Acceptance and limitations

- Tests exercise accessors, manual/automatic constructors, zero-argument overload, builder completion and resolution, and valid consumer highlighting without compiling the entity.
- Qualified-name resolution of the generated nested Builder is provided by an element finder as well as the augmentation provider. Neither modifies editor source nor suppresses general compiler diagnostics.
- See docs/Code-Generation-and-IDE.md for generation policy and storage limitations. Use Maven as authoritative diagnostic/compiler. Other refactorings (rename across synthetic methods, generate/override actions, mixed Lombok generation on one class, incremental IDE/compiler changes) must still be verified. The exact build restriction avoids implying support for untested IntelliJ versions. See the verification record in quality/release-history/INTELLIJ-0.4.0-VERIFICATION.txt.

## Container diagnostics (0.4.0)

The enabled-by-default MeteorContainer inspection reports invalid @Implement
fields/methods/identifier arity, invalid @Register providers and Void service
contracts, duplicate local erased keys, ambiguous injected constructors and
@ServiceComponent on non-concrete types. Only the actual Meteor annotation
qualified names are recognized. Private members remain valid (runtime fallback).
The APT processor is authoritative for full compile-time rules. This release
does not synthesize any new methods on a container class: companions are
normal generated Java, visible after annotation processing. No changes to
Storage AST generation or its PSI augmentation were needed. See
docs/Code-Generation-and-IDE.md.
