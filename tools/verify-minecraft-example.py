#!/usr/bin/env python3
"""Smoke test the Minecraft status reference with Maven-built module JARs."""
from pathlib import Path
import os,sys,subprocess,xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
NS={"m":"http://maven.apache.org/POM/4.0.0"}
VERSION=ET.parse(ROOT/"build/meteor-parent/pom.xml").findtext("m:version",namespaces=NS)
modules=[
    *("foundation/core/core-"+n for n in ("api","concurrency","lifecycle","events")),
    "minecraft/minecraft-model",
    *("minecraft/players/minecraft-players-"+n for n in ("api","runtime")),
    *("minecraft/status/minecraft-status-"+n for n in ("api","runtime")),
    *("declarative/expressions/expressions-"+n for n in ("api","compiler","runtime")),
    "declarative/placeholders/placeholders-api",
    *("declarative/text/text-"+n for n in ("api","legacy","compiler")),
]
jars=[ROOT/m/"target"/f"{Path(m).name}-{VERSION}.jar" for m in modules]
missing=[p for p in jars if not p.is_file()]
if missing:sys.exit("Run Maven verify first. Missing JARs:\n"+"\n".join(map(str,missing)))
java=str(Path(os.environ["JAVA_HOME"])/"bin"/("java.exe" if os.name=="nt" else "java")) if "JAVA_HOME" in os.environ else "java"
sys.exit(subprocess.run([java,"--class-path",os.pathsep.join(map(str,jars)),str(ROOT/"examples/minecraft/MinecraftStatusExample.java")],cwd=ROOT).returncode)
