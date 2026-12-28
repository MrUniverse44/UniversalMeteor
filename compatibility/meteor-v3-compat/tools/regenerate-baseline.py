#!/usr/bin/env python3
"""Compile selected actual v3 sources with JDK25 and historical SDKs; emit public/protected JVM descriptors.
No source rewriting; old classes live only in the temporary directory, never in v4 artifacts.
"""
import argparse, pathlib, re, subprocess, tempfile
p=argparse.ArgumentParser()
p.add_argument("--legacy",required=True,type=pathlib.Path)
p.add_argument("--jdk",required=True,type=pathlib.Path)
p.add_argument("--sdk-classpath",required=True)
p.add_argument("--output",type=pathlib.Path,default=pathlib.Path(__file__).resolve().parents[1]/"src/test/resources/baseline/v3-public-protected.tsv")
p.add_argument("--classes",type=pathlib.Path,help="Optional scratch output of compiled v3 classes for binary smoke test; never ship these")
a=p.parse_args()
files=[]
for module in ("implements","utilities","color-api"):
    files.extend(sorted((a.legacy/module/"src/main/java").rglob("*.java")))
files.extend(sorted((a.legacy/"storage/src/main/java/me/blueslime/meteor/storage/interfaces").glob("*.java")))
assert files and len(files)>=25, "Missing original source modules"
with tempfile.TemporaryDirectory() as td:
    classes=pathlib.Path(td)/"classes";classes.mkdir()
    subprocess.run([str(a.jdk/"bin/javac"),"--release","25","-parameters","-cp",a.sdk_classpath,"-d",str(classes),*map(str,files)],check=True)
    rows=[]
    for path in sorted(classes.rglob("*.class")):
        name=".".join(path.relative_to(classes).with_suffix("").parts)
        out=subprocess.check_output([str(a.jdk/"bin/javap"),"-protected","-s","-classpath",str(classes)+":"+a.sdk_classpath,name],text=True)
        header=next((line for line in out.splitlines() if line.startswith(("public ","protected ")) and line.endswith("{")),None)
        if header is None:continue
        rows.append((name,"type","-", "-", "public" if header.startswith("public ") else "protected","-"))
        prior=None
        for line in out.splitlines():
            t=line.strip()
            if t.startswith(("public ","protected ")) and t.endswith(";"):
                prior=t
            elif t.startswith("descriptor: ") and prior:
                descriptor=t.removeprefix("descriptor: ")
                access=prior.split()[0];static="static" if " static " in prior else "instance"
                if "(" in prior:
                    member=prior.split("(",1)[0].split()[-1];member="<init>" if member==name else member
                    kind="method"
                else:
                    member=prior.rstrip(";").split()[-1];kind="field"
                rows.append((name,kind,member,descriptor,access,static));prior=None
    a.output.parent.mkdir(parents=True,exist_ok=True)
    a.output.write_text("class\tkind\tmember\tdescriptor\taccess\tstaticness\n"+"\n".join("\t".join(x) for x in rows)+"\n")
    if a.classes:
        import shutil
        if a.classes.exists():raise RuntimeError("scratch class output already exists")
        shutil.copytree(classes,a.classes)
    print(f"Baseline: {sum(row[1]=='type' for row in rows)} types, {sum(row[1]!='type' for row in rows)} public/protected members from {len(files)} unmodified source files")
