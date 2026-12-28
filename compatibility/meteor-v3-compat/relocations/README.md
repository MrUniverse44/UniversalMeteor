# Relocation staging templates (v4 only)

These three Maven POM-only artifacts intentionally contain no class files. They are not included in the default reactor and cannot change already published v3 coordinates.

- me.blueslime.meteor:implements:4.0.0-SNAPSHOT → container-runtime:4.0.0-SNAPSHOT
- me.blueslime.meteor:color-api:4.0.0-SNAPSHOT → meteor-v3-compat:4.0.0-SNAPSHOT
- me.blueslime.meteor:utilities:4.0.0-SNAPSHOT → meteor-v3-compat:4.0.0-SNAPSHOT

Stage only after verifying the target artifacts. For local downstream Maven testing install a POM, not a JAR, using the standard Maven Install Plugin's install-file goal with file=path/to/implements.pom and pomFile=the same path, packaging=pom, generatePom=false. This can be done with a dedicated staging repository. At publication use the reviewed release version in both source and target relocation versions, and validate Maven resolution against a temporary repository. Do not deploy over 3.4.0-UMR or claim that moving Maven XML upgrades all Java source/binary callers.

Storage and platform coordinates are deliberately **not** relocated: their old classes, APIs, data layouts, or platform bootstrap mechanisms are not interchangeable. The migration map lists the explicit replacement modules and required consumer edits.
