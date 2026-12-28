#!/usr/bin/env python3
"""Run neutral storage on separate Maven-built module JARs with a disposable YAML store."""
import argparse
from pathlib import Path
import os
import subprocess
import sys
import tempfile
import xml.etree.ElementTree as ET
ROOT=Path(__file__).resolve().parents[1]
NS={"m":"http://maven.apache.org/POM/4.0.0"}
PARENT=ET.parse(ROOT/"build/meteor-parent/pom.xml").getroot()
VERSION=PARENT.findtext("m:version",namespaces=NS)
modules=[
 "foundation/core/core-api","foundation/core/core-concurrency","foundation/core/core-lifecycle",
 "foundation/core/core-events","data/serialization/serialization-api","data/serialization/serialization-json",
 "data/configuration/configuration-api","data/configuration/configuration-runtime","data/configuration/configuration-yaml",
 *("data/storage/storage-"+name for name in ("api","codec","runtime","yaml")),
]
parser=argparse.ArgumentParser(description=__doc__);parser.add_argument("--maven-repo",type=Path,default=Path.home()/".m2/repository");args=parser.parse_args()
jars=[ROOT/module/"target"/f"{Path(module).name}-{VERSION}.jar" for module in modules]
version=PARENT.findtext("m:properties/m:snakeyaml.version",namespaces=NS)
jars.append(args.maven_repo.resolve()/"org/yaml/snakeyaml"/version/f"snakeyaml-{version}.jar")
gson=PARENT.findtext("m:properties/m:gson.version",namespaces=NS)
jars.append(args.maven_repo.resolve()/"com/google/code/gson/gson"/gson/f"gson-{gson}.jar")
missing=[jar for jar in jars if not jar.is_file()]
if missing:sys.exit("Run Maven verify first. Missing JARs:\n"+"\n".join(map(str,missing)))
java=str(Path(os.environ["JAVA_HOME"])/"bin"/("java.exe" if os.name=="nt" else "java")) if "JAVA_HOME" in os.environ else "java"
with tempfile.TemporaryDirectory(prefix="meteor-storage-example-") as tmp:
    sys.exit(subprocess.run([java,"--class-path",os.pathsep.join(map(str,jars)),str(ROOT/"examples/storage/StorageExample.java"),tmp],cwd=ROOT).returncode)
