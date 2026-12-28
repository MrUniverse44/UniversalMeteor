# Core lifecycle + real container example

Run from the repository root with JDK 25, after applying Foundation 01/01B/01C/02:

```bash
./mvnw -pl :core-lifecycle,:container-runtime -am clean verify
python3 tools/verify-lifecycle-example.py
```

On Windows use `mvnw.cmd` and `py -3 tools/verify-lifecycle-example.py`. The script reads the current version from meteor-parent and runs the Java 25 source launcher with only the four Maven-built runtime JARs. The example exercises the actual registry and both lifecycle outcomes. Its database and player implementation are test doubles; no network access or driver is required. It is intentionally external to the runtime Maven graph. The CI Linux default build also runs this fixture after Maven verify.
