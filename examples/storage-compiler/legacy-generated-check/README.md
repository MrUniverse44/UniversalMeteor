# Legacy mapper regression fixture (JDK 25)

Run the documented Maven reactor install and consumer verify first. Set `MASTER` to a checkout of the original v3 master tree and `BSON` to the BSON 5.13.0 jar. Run from the v4 repository root on Bash:

```bash
test -f "$BSON"
CHECK=examples/storage-compiler/legacy-generated-check
OUT=$(mktemp -d)
CP="$BSON:data/storage/storage-api/target/classes:examples/storage-compiler/maven-consumer/target/classes"
javac -cp "$CP" -d "$OUT" \
  "$CHECK/stubs/me/blueslime/meteor/platforms/api/service/PlatformService.java" \
  "$MASTER/storage/src/main/java/me/blueslime/meteor/storage/mapper/ObjectMapper.java" \
  "$MASTER/utilities/src/main/java/me/blueslime/meteor/utilities/consumer/PluginConsumer.java" \
  "$CHECK/LegacyGeneratedRoundTrip.java"
java -cp "$CP:$OUT" LegacyGeneratedRoundTrip
```

The sole stub isolates the old mapper's logger, and fails loudly if it logs an error. The mapper itself and PluginConsumer are original v3 source files. No live database, driver, old platform runtime or original framework is simulated. This verifies document serialization/deserialization and default metadata, not database integration. Do not include stubs in runtime artifacts.
