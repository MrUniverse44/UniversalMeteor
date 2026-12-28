#!/usr/bin/env python3
"""Generate exact direct dependency catalogs from the Maven reactor (no fetching).
Use --check in CI to detect stale documentation after adding/removing a module.
"""
from pathlib import Path
import argparse
import csv
import io
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
NS = {"m": "http://maven.apache.org/POM/4.0.0"}
GROUP = "me.blueslime.meteor"


def get(element, name, default=""):
    return element.findtext("m:" + name, default=default, namespaces=NS).strip()


def elements(element, path):
    return element.findall("/".join("m:" + part for part in path.split("/")), NS)


def collect(path, profile, seen):
    path = path.resolve()
    if not path.is_relative_to(ROOT) or path in seen:
        raise ValueError("Invalid or repeated reactor path: " + str(path))
    seen.add(path)
    model = ET.parse(path).getroot()
    children = [(module.text.strip(), profile) for module in elements(model, "modules/module")]
    for config in elements(model, "profiles/profile"):
        label = get(config, "id")
        for module in elements(config, "modules/module"):
            effective = label if profile == "default" else profile + "+" + label
            children.append((module.text.strip(), effective))
    if not children:
        yield path, profile, model
    for module, label in children:
        yield from collect(path.parent / module / "pom.xml", label, seen)


def tsv(header, rows):
    output = io.StringIO(newline="")
    writer = csv.writer(output, delimiter="\t", lineterminator="\n")
    writer.writerow(header)
    writer.writerows(rows)
    return output.getvalue()


def scope_label(value, scope, optional=False):
    label = value if scope == "compile" else f"{value}:{scope}"
    return label + ":optional" if optional else label


def catalogs():
    parent = ET.parse(ROOT / "build/meteor-parent/pom.xml").getroot()
    props = {e.tag.rsplit("}", 1)[-1]: (e.text or "").strip()
             for e in elements(parent, "properties/*")}
    managed = {(get(d, "groupId"), get(d, "artifactId")):
               (get(d, "version"), get(d, "scope", "compile"))
               for d in elements(parent, "dependencyManagement/dependencies/dependency")}
    modules, usage = [], {}
    for path, profile, model in sorted(collect(ROOT / "pom.xml", "default", set()),
                                       key=lambda item: str(item[0])):
        artifact = get(model, "artifactId")
        internal, external = [], []
        for d in elements(model, "dependencies/dependency"):
            group, name = get(d, "groupId"), get(d, "artifactId")
            scope = get(d, "scope", managed.get((group, name), ("", "compile"))[1])
            optional = get(d, "optional", "false").lower() == "true"
            if group == GROUP:
                internal.append(scope_label(name, scope, optional))
            else:
                external.append(scope_label(group + ":" + name, scope, optional))
                usage.setdefault((group, name), set()).add(scope_label(artifact, scope, optional))
        for plugin in elements(model, "build/plugins/plugin"):
            if get(plugin, "artifactId") != "maven-compiler-plugin":
                continue
            for d in elements(plugin, "configuration/annotationProcessorPaths/path"):
                group, name = get(d, "groupId"), get(d, "artifactId")
                if group != GROUP:
                    usage.setdefault((group, name), set()).add(artifact + ":processor")
        modules.append((artifact, path.parent.relative_to(ROOT).as_posix(),
                        get(model, "packaging", "jar"), profile,
                        ",".join(sorted(internal)), ",".join(sorted(external))))

    external_rows = []
    for (group, artifact), (value, scope) in sorted(managed.items()):
        if group == GROUP:
            continue
        prop = ""
        if value.startswith("${") and value.endswith("}"):
            prop = value[2:-1]
            value = props.get(prop, value)
        if scope != "compile":
            prop += f" ({scope})"
        external_rows.append((group, artifact, value, prop,
                              ",".join(sorted(usage.get((group, artifact), ()))) or "managed only; add dependency when needed"))
    return {
        "MODULES.tsv": tsv(("artifactId", "path", "packaging", "profiles", "internals", "externals"), modules),
        "EXTERNAL-DEPENDENCIES.tsv": tsv(("groupId", "artifactId", "version", "property", "used-by"), external_rows),
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true")
    args = parser.parse_args()
    stale = []
    for filename, content in catalogs().items():
        path = ROOT / "quality" / "module-catalog" / filename
        if args.check:
            if not path.is_file() or path.read_text(encoding="utf-8") != content:
                stale.append(filename)
        else:
            path.write_text(content, encoding="utf-8", newline="\n")
    if stale:
        raise SystemExit("Stale module catalogs: " + ", ".join(stale))
    print("PASS: module and external dependency catalogs")


if __name__ == "__main__":
    main()
