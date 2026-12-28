#!/usr/bin/env python3
"""Run the generated-index extension runtime regression against the Maven-built runtime JARs."""
from pathlib import Path
import os
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
VERSION = ET.parse(ROOT / "build/meteor-parent/pom.xml").getroot().findtext("m:version", namespaces=NS)
MODULES = [
    "foundation/core/core-api",
    "foundation/core/core-lifecycle",
    "foundation/core/core-concurrency",
    "foundation/core/core-events",
    "foundation/core/core-time",
    "foundation/container/container-api",
    "foundation/container/container-runtime",
    "foundation/container/container-processor",
    "foundation/extensions/extensions-api",
    "foundation/extensions/extensions-loader",
    "foundation/extensions/extensions-runtime",
    "foundation/extensions/extensions-processor",
]
jars = [ROOT / module / "target" / f"{Path(module).name}-{VERSION}.jar" for module in MODULES]
missing = [jar for jar in jars if not jar.is_file()]
if missing:
    sys.exit("Missing built JAR(s); run Maven verify first:\n" + "\n".join(str(jar) for jar in missing))

java = "java"
if os.environ.get("JAVA_HOME"):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
source = ROOT / "examples/extension-runtime/ExtensionRuntimeExample.java"
result = subprocess.run([java, "--class-path", os.pathsep.join(map(str, jars)), str(source)], cwd=ROOT)
sys.exit(result.returncode)
