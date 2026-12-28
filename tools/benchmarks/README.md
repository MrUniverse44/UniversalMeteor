# Storage-scale reference probe

StorageScaleProbe.java is a small end-to-end comparison fixture, not a JMH
benchmark. It checks exact results on every operation and prints elapsed insertion
time plus latency percentiles for selective counts and sorted pages. Run it using
the same Java 25 runtime, driver version, heap and flags on each source revision.
It uses SQLite memory mode with one Hikari connection and deterministic data; this
is not disk durability/network latency or real production throughput.

Build/install the isolated revision with Java 25. On Linux:

    ./mvnw -pl :storage-sqlite -am install -DskipTests
    ./mvnw -pl :storage-sqlite dependency:build-classpath -Dmdep.outputFile=target/classpath.txt
    CP="data/storage/storage-sqlite/target/classes:$(cat data/storage/storage-sqlite/target/classpath.txt)"
    javac -cp "$CP" -d /tmp/meteor-storage-probe tools/benchmarks/StorageScaleProbe.java
    java --enable-native-access=ALL-UNNAMED -Xms256m -Xmx512m -cp "/tmp/meteor-storage-probe:$CP" audit.StorageScaleProbe 10000 35
    java --enable-native-access=ALL-UNNAMED -Xms256m -Xmx512m -cp "/tmp/meteor-storage-probe:$CP" audit.StorageScaleProbe 100000 35

For source revisions without the probe, copy the same file from the newer revision.
The setup invokes indexed() if available, falling back to the prior field API
when it is not. Older v4 does not provide secondary native indexes; both sides
use the identical predicates and expected data. For a less variable result, repeat
in isolated forks on an idle machine with a longer sample count and dedicated
database fixture; report insertion time and storage overhead as well as reads.

## Atomic batch (phase 22)

Use the same Maven consumer classpath from above and compile
`tools/benchmarks/StorageBatchProbe.java`. Run:

    java --enable-native-access=ALL-UNNAMED -Xms256m -Xmx512m -cp "/tmp/meteor-storage-probe:$CP" audit.StorageBatchProbe 10000 3

Alternates one-document insertion and bounded atomic batches on an identical
indexed schema with a unique alias. Includes warmup, count and payload checks.
Median wall-clock times on the shared development fixture: 1825.5 ms versus
827.4 ms (2.21x). Not a disk/remote latency prediction; no claim about unsupported
atomic batch modes on Mongo standalone or Valkey.
