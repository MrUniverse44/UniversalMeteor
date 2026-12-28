#!/usr/bin/env python3
"""Launch the functional standalone example using separately built Maven reactor JARs."""
from pathlib import Path
import argparse
import os
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
PARENT = ET.parse(ROOT / "build/meteor-parent/pom.xml").getroot()
VERSION = PARENT.findtext("m:version", namespaces=NS)
MODULES = [
    *("foundation/core/core-" + m for m in ("api", "concurrency", "events", "lifecycle", "time", "logging")),
    *("foundation/container/container-" + m for m in ("api", "runtime")),
    *("foundation/extensions/extensions-" + m for m in ("api", "loader", "runtime")),
    "data/serialization/serialization-api",
    *("data/configuration/configuration-" + m for m in ("api", "runtime", "yaml")),
    *("platforms/common/platform-" + m for m in ("api", "events", "runtime", "scheduler")),
    *("platforms/common/commands/commands-" + m for m in ("api", "runtime")),
    *("platforms/standalone/standalone-" + m for m in ("core", "events", "scheduler", "extensions", "commands")),
]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--maven-repo", type=Path, default=Path.home() / ".m2/repository")
parser.add_argument("--data-dir", type=Path, help="Explicit local host directory for interactive operation")
parser.add_argument("--smoke", action="store_true", help="Automated smoke run in a disposable directory")
args = parser.parse_args()
if not args.smoke and args.data_dir is None:
    parser.error("provide --data-dir for interactive operation, or --smoke")
if args.smoke and args.data_dir is not None:
    parser.error("--smoke always uses its own temporary directory")
jars = [ROOT / module / "target" / f"{Path(module).name}-{VERSION}.jar" for module in MODULES]
for group, artifact, prop in [
    ("org/yaml", "snakeyaml", "snakeyaml.version"),
    ("org/slf4j", "slf4j-api", "slf4j.version"),
]:
    version = PARENT.findtext("m:properties/m:" + prop, namespaces=NS)
    jars.append(args.maven_repo.resolve() / group / artifact / version / f"{artifact}-{version}.jar")
missing = [jar for jar in jars if not jar.is_file()]
if missing:
    sys.exit("Run Maven verify first (standalone-commands -am). Missing JARs:\n" + "\n".join(map(str, missing)))
java = "java"
if os.environ.get("JAVA_HOME"):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
def run(directory, smoke=False):
    command = [java, "--class-path", os.pathsep.join(map(str, jars)),
               str(ROOT / "examples/standalone/StandaloneMain.java"), str(directory)]
    if smoke:
        command.append("--smoke")
    return subprocess.run(command, cwd=ROOT).returncode
if args.smoke:
    with tempfile.TemporaryDirectory(prefix="meteor-standalone-smoke-") as tmp:
        sys.exit(run(Path(tmp), True))
sys.exit(run(args.data_dir.resolve()))
