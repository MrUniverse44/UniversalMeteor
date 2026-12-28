#!/usr/bin/env python3
"""Execute neutral commands integration example from built reactor JARs."""
from pathlib import Path
import os
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
VERSION = ET.parse(ROOT / "build/meteor-parent/pom.xml").getroot().findtext("m:version", namespaces=NS)
MODULES = [
    *("foundation/core/core-" + module for module in ("api", "concurrency", "events", "lifecycle", "time")),
    "foundation/container/container-api", "foundation/extensions/extensions-api",
    *("platforms/common/platform-" + module for module in ("api", "scheduler")),
    *("platforms/common/commands/commands-" + module for module in ("api", "runtime")),
]
jars = [ROOT / module / "target" / f"{Path(module).name}-{VERSION}.jar" for module in MODULES]
missing = [jar for jar in jars if not jar.is_file()]
if missing:
    sys.exit("Run Maven verify first. Missing JARs:\n" + "\n".join(map(str, missing)))
java = "java"
if os.environ.get("JAVA_HOME"):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
sys.exit(subprocess.run([java, "--class-path", os.pathsep.join(map(str, jars)),
                         str(ROOT / "examples/commands/CommandsExample.java")], cwd=ROOT).returncode)
