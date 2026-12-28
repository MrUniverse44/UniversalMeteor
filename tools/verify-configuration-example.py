#!/usr/bin/env python3
"""Run the real-JAR configuration regression and optionally check a supplied PixelMOTD source ZIP."""
from pathlib import Path
import argparse
import os
import subprocess
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
PARENT = ET.parse(ROOT / "build/meteor-parent/pom.xml").getroot()
VERSION = PARENT.findtext("m:version", namespaces=NS)
MODULES = [
    "foundation/core/core-api",
    "foundation/core/core-concurrency",
    "foundation/core/core-events",
    "data/serialization/serialization-api",
    "data/serialization/serialization-json",
    "data/configuration/configuration-api",
    "data/configuration/configuration-runtime",
    "data/configuration/configuration-yaml",
]
parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument("--maven-repo", type=Path, default=Path.home() / ".m2/repository")
parser.add_argument("--pixelmotd-zip", type=Path)
args = parser.parse_args()
jars = [ROOT / module / "target" / f"{Path(module).name}-{VERSION}.jar" for module in MODULES]
for group, artifact in [("com/google/code/gson", "gson"), ("org/yaml", "snakeyaml")]:
    version = PARENT.findtext(f"m:properties/m:{artifact}.version", namespaces=NS)
    jars.append(args.maven_repo.resolve() / group / artifact / version / f"{artifact}-{version}.jar")
missing = [jar for jar in jars if not jar.is_file()]
if missing:
    sys.exit("Missing built/dependency JAR(s); run Maven verify first:\n" + "\n".join(str(jar) for jar in missing))
java = "java"
if os.environ.get("JAVA_HOME"):
    java = str(Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java"))
source = ROOT / "examples/configuration/ConfigurationExample.java"
command = [java, "--class-path", os.pathsep.join(map(str, jars)), str(source)]
if args.pixelmotd_zip:
    command.append(str(args.pixelmotd_zip.resolve()))
sys.exit(subprocess.run(command, cwd=ROOT).returncode)
