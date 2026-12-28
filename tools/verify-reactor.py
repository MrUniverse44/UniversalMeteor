#!/usr/bin/env python3
"""Validate every Maven reactor configuration without fetching dependencies.
Run from any directory; Python 3.10+ (standard library only).
This checks architecture and Maven declarations, not Java compilation.
"""
from pathlib import Path
from itertools import combinations
import re
import sys
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
PARENT = ROOT / "build/meteor-parent/pom.xml"
NS = {"p": "http://maven.apache.org/POM/4.0.0"}
GROUP = "me.blueslime.meteor"
PROFILES = ("integrations", "experimental", "future")
def fail(msg):
    raise ValueError(msg)

def get(e, name, default=""):
    return e.findtext("p:" + name, default, NS).strip()

def items(e, path):
    return e.findall("/".join("p:" + s for s in path.split("/")), NS)

def rel(p):
    return p.relative_to(ROOT).as_posix()

def check_inside(p):
    if not p.is_relative_to(ROOT) or not p.is_file():
        fail(f"Missing or out-of-tree POM: {p}")

pmodel = ET.parse(PARENT).getroot()
version = get(pmodel, "version")
if get(pmodel, "groupId") != GROUP or not re.fullmatch(r"4\.\d+\.\d+(?:-SNAPSHOT)?", version):
    fail("Invalid central Meteor coordinates")
props = {e.tag.split("}")[-1]: (e.text or "").strip() for e in items(pmodel, "properties/*")}
if props.get("maven.compiler.release") != "25":
    fail("Parent must compile --release 25")
managed = {}
for d in items(pmodel, "dependencyManagement/dependencies/dependency"):
    key = (get(d, "groupId"), get(d, "artifactId"), get(d, "type", "jar"))
    if key in managed:
        fail(f"Duplicate dependencyManagement: {key}")
    v = get(d, "version")
    if not v:
        fail(f"No version in dependencyManagement: {key}")
    if v.startswith("${") and v.endswith("}") and v[2:-1] not in {*props, "project.version"}:
        fail(f"Unresolved version property {v}: {key}")
    managed[key] = v

def reactor(enabled):
    by_path = {}
    aids = {}
    stack = [ROOT / "pom.xml"]
    while stack:
        p = stack.pop().resolve()
        check_inside(p)
        if p in by_path:
            fail(f"Duplicate reactor module path: {rel(p)}")
        root = ET.parse(p).getroot()
        a = get(root, "artifactId")
        if not a or a in aids:
            fail(f"Duplicate/missing artifactId {a}: {rel(p)}")
        aids[a] = p
        by_path[p] = root
        selected = items(root, "modules/module")
        for profile in items(root, "profiles/profile"):
            if get(profile, "id") in enabled:
                selected += items(profile, "modules/module")
        for module in selected:
            stack.append((p.parent / (module.text or "").strip() / "pom.xml"))
        if selected and get(root, "packaging", "jar") != "pom":
            fail(f"Aggregator must use packaging pom: {rel(p)}")
        if p != PARENT:
            parent = root.find("p:parent", NS)
            if parent is None or get(parent, "artifactId") != "meteor-parent" or get(parent, "groupId") != GROUP or get(parent, "version") != version:
                fail(f"Incorrect parent: {rel(p)}")
            if (p.parent / get(parent, "relativePath", "../pom.xml")).resolve() != PARENT:
                fail(f"Incorrect parent relativePath: {rel(p)}")
            if get(root, "version") or get(root, "groupId"):
                fail(f"Version or groupId must be inherited: {rel(p)}")
            direct_props = {e.tag.split("}")[-1]: e.text for e in items(root,"properties/*")}
            if any(k in direct_props for k in ("maven.compiler.release", "maven.compiler.source", "maven.compiler.target")):
                fail(f"Do not override Java baseline: {rel(p)}")
        if p != PARENT:
            for compiler in items(root, "build/plugins/plugin"):
                if get(compiler, "artifactId") != "maven-compiler-plugin":
                    continue
                cfg = compiler.find("p:configuration", NS)
                if cfg is None:
                    continue
                overrides = any(cfg.find("p:" + option, NS) is not None for option in ("release", "source", "target"))
                if overrides:
                    if (a, rel(p)) not in {("storage-javac", "data/storage/storage-javac/pom.xml"), ("container-javac", "foundation/container/container-javac/pom.xml")} or get(cfg,"release") or get(cfg,"source") != "25" or get(cfg,"target") != "25":
                        fail(f"Forbidden Java baseline override: {rel(p)}")
        if root.find("p:properties/p:maven.compiler.source", NS) is not None or root.find("p:properties/p:maven.compiler.target", NS) is not None:
            fail(f"Use release, not source/target: {rel(p)}")

    graph = {a: set() for a in aids}
    direct = {}
    for p, root in by_path.items():
        a = get(root, "artifactId")
        direct[a] = []
        seen = set()
        for d in items(root, "dependencies/dependency"):
            group, name = get(d, "groupId"), get(d, "artifactId")
            typ, scope = get(d, "type", "jar"), get(d, "scope", "compile")
            coord = group, name, typ
            if coord in seen:
                fail(f"Duplicate direct dependency {coord}: {rel(p)}")
            seen.add(coord)
            direct[a].append((group,name,scope))
            if coord not in managed:
                fail(f"Unmanaged dependency {coord}: {rel(p)}")
            if get(d, "version"):
                fail(f"Inline dependency version {coord}: {rel(p)}")
            if group == GROUP:
                if name in {"storage-javac", "container-javac", "storage-processor", "container-processor", "extensions-processor", "commands-processor"} and scope != "test":
                    fail(f"Compiler tool must not be an ordinary dependency: {a} -> {name}; use the processor path")
                if name not in aids:
                    fail(f"{a} -> {name}: dependency not present in active reactor {sorted(enabled)}")
                target_pack = get(by_path[aids[name]], "packaging", "jar")
                if typ != target_pack:
                    fail(f"{a} -> {name}: expected type {target_pack}, got {typ}")
                graph[a].add(name)
            if scope == "system" or get(d, "systemPath"):
                fail(f"System-scope dependency not allowed: {rel(p)}")
    # Maven's parent constraints are also edges.
    for a in aids:
        if a != "meteor-parent":
            graph[a].add("meteor-parent")
    marks = {}
    order = []
    def visit(a, chain):
        if marks.get(a) == 1:
            fail("Dependency cycle: " + " -> ".join(chain + [a]))
        if marks.get(a) == 2:
            return
        marks[a] = 1
        for d in sorted(graph[a]):
            visit(d, chain + [a])
        marks[a] = 2
        order.append(a)
    for a in sorted(graph):
        visit(a, [])
    forbidden_sdk = {"org.spigotmc", "io.papermc.paper", "com.velocitypowered",
                     "org.spongepowered", "net.fabricmc.fabric-api", "net.neoforged",
                     "net.minecraftforge", "net.fabricmc", "net.neoforged.fancymodloader", "com.hypixel.hytale",
                     "ru.hytalemodding.lineage", "com.viaversion", "com.github.retrooper", "me.clip",
                     "net.skinsrestorer", "me.lucko"}
    def neutral(path):
        name=rel(path)
        return name.startswith(("foundation/","data/","messaging/","declarative/","minecraft/",
                                "platforms/common/","compute/","integrations/valkey-client/"))
    def closure(a):
        visited=set(); work=[a]
        while work:
            b=work.pop()
            if b in visited:continue
            visited.add(b);work.extend(graph[b]-visited)
        return visited
    for a,p in aids.items():
        if neutral(p):
            for b in closure(a):
                bpath=rel(aids[b])
                if bpath.startswith(("platforms/minecraft/","platforms/hytale/","platforms/standalone/standalone-javalin/","integrations/minecraft/","bundles/","distribution/","compatibility/","quality/")):
                    fail(f"Neutral module {a} depends on concrete adapter {b}")
                for group,name,scope in direct[b]:
                    if (group in forbidden_sdk or group == "io.javalin" or group.startswith("org.eclipse.jetty")
                            or (group=="net.md-5" and name=="bungeecord-api")):
                        fail(f"SDK leaked into {a} via {b}: {group}:{name}")
        for group,name,scope in direct[a]:
            if group in forbidden_sdk or (group=="net.md-5" and name=="bungeecord-api"):
                # Commodore is a selected integration library, not platform-provided.
                if name != "commodore" and scope != "provided":
                    fail(f"Platform dependency must be provided: {a} -> {name}")
        if a.startswith(("storage-","messaging-")) and a not in {"storage-all","messaging-all"}:
            other = "messaging-" if a.startswith("storage-") else "storage-"
            if any(b.startswith(other) for b in closure(a)):
                fail(f"Storage and messaging are coupled: {a}")
    # Runtime-only closure guards: test fixtures may exercise concrete implementations,
    # but selecting one optional capability must not pull an unrelated format, engine, or adapter.
    def runtime_closure(a):
        visited=set(); work=[a]
        while work:
            b=work.pop()
            if b in visited: continue
            visited.add(b)
            work.extend(name for group,name,scope in direct[b]
                        if group==GROUP and scope not in {"test","provided"} and name not in visited)
        return visited
    isolated_prefixes={
        "platform-runtime": ("configuration-","serialization-","storage-","messaging-","minecraft-"),
        "standalone-core": ("standalone-javalin",),
        "standalone-bundle": ("standalone-javalin",),
        "platform-configuration": ("configuration-yaml","serialization-json","storage-","messaging-","minecraft-"),
        "minecraft-status-runtime": ("platform-","storage-","messaging-","minecraft-players-","minecraft-network-"),
        "minecraft-network-host": ("minecraft-status-client","minecraft-network-probe","minecraft-network-messaging","storage-","messaging-"),
        "minecraft-network-probe-host": ("minecraft-network-messaging","storage-","messaging-"),
        "minecraft-status-refresh": ("minecraft-status-runtime","storage-","messaging-","minecraft-network-","minecraft-players-"),
        "minecraft-players-runtime": ("minecraft-status-","minecraft-network-","storage-","messaging-"),
        "pixelmotd-reference": ("storage-","messaging-","minecraft-network-messaging","bukkit-","paper-","velocity-","bungeecord-","folia-"),
    }
    engine_groups={"org.mongodb","org.mariadb.jdbc","com.mysql","org.postgresql","org.xerial",
                   "io.valkey","redis.clients","com.rabbitmq"}
    for module,prefixes in isolated_prefixes.items():
        if module not in aids: continue
        for inherited in runtime_closure(module):
            if inherited != module and inherited.startswith(prefixes):
                fail(f"Unrelated runtime capability leaked into {module} via {inherited}")
            for group,name,scope in direct[inherited]:
                if group in engine_groups and scope not in {"test","provided"}:
                    fail(f"Engine driver leaked into {module} via {inherited}: {group}:{name}")
                if module in {"platform-runtime","platform-configuration"} and group in {"org.yaml","com.google.code.gson"} and scope not in {"test","provided"}:
                    fail(f"Serialization implementation leaked into {module} via {inherited}: {group}:{name}")
    return by_path, aids, order

def main():
    union=set()
    for n in range(len(PROFILES)+1):
        for combo in combinations(PROFILES,n):
            by_path,aids,order=reactor(set(combo))
            union.update(by_path)
            jars=sum(get(e,"packaging","jar")=="jar" for e in by_path.values())
            print(f"OK {','.join(combo) or 'default'}: {len(aids)} projects, {jars} JAR modules")
    # Every POM of the v4 layout must appear in at least one profile.
    # Old root directories may temporarily remain during a migration; they are not part of v4.
    groups=("build","foundation","data","messaging","declarative","minecraft","platforms","integrations",
            "compute","bundles","compatibility","distribution","quality")
    expected={ROOT/"pom.xml"}
    for folder in groups:
        expected.update(p.resolve() for p in (ROOT/folder).rglob("pom.xml") if "target" not in p.relative_to(ROOT).parts)
    missing=expected-union
    if missing:
        fail("Orphan POMs: " + ", ".join(sorted(rel(p) for p in missing)))
    print(f"Verified {len(union)} POMs across all 8 profile combinations; no unresolved internal edges or dependency cycles.")
    print("This is structural verification; actual Maven dependency resolution and Java tests run separately.")
if __name__=="__main__":
    try:main()
    except (ValueError, ET.ParseError) as e:
        print(f"ERROR: {e}",file=sys.stderr);sys.exit(1)
