# Build support: artifact integrity manifest (opt-in)

This future-profile tool is deliberately outside application bundles. It has no
production dependencies. It complements Maven and the repository's publication
checker with a canonical, sorted SHA-256/size inventory of an isolated artifact
directory. It rejects symbolic links, nonregular files, paths that can escape
the directory, duplicates, malformed UTF-8 and unexpected artifacts.

Build and run:
```sh
./mvnw -Pfuture -pl :meteor-build-support -am package
java -cp build/meteor-build-support/target/meteor-build-support-4.0.0-SNAPSHOT.jar \
  me.blueslime.meteor.build.support.ArtifactManifestCli create /path/to/stage /path/to/stage.manifest
java -cp build/meteor-build-support/target/meteor-build-support-4.0.0-SNAPSHOT.jar \
  me.blueslime.meteor.build.support.ArtifactManifestCli verify /path/to/stage /path/to/stage.manifest
```

Keep the manifest outside the scanned directory. Stop artifact writers before
scanning. A digest does not establish origin: if a deployment pipeline has an
independently trusted Ed25519 public key, ArtifactManifest.sign and
verifySignature support detached signatures. Keys remain with the operator;
the tool does not create or publish production credentials.

This is not a second Maven build framework, nor a replacement for dependency,
licensing, bytecode, or native runtime verification.
