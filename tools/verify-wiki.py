#!/usr/bin/env python3
"""Validate the Markdown pages intended for the GitHub Wiki."""
from pathlib import Path
from urllib.parse import unquote, urlsplit
import re

ROOT = Path(__file__).resolve().parents[1]
DOCS = ROOT / "docs"
PAGE_LINK = re.compile(r"(?<!!)\[[^\]\n]+\]\(([^\s)]+)\)")
WIKI_LINK = re.compile(r"\[\[([^\]\n]+)\]\]")


def fail(message):
    raise SystemExit(message)


def outside_fences(source, name):
    fence = None
    for number, line in enumerate(source.splitlines(), 1):
        match = re.match(r"^\s*(`{3,}|~{3,})(.*)$", line)
        if match:
            marker = match.group(1)
            if fence is None:
                fence = (marker[0], len(marker))
                continue
            if marker[0] == fence[0] and len(marker) >= fence[1] and not match.group(2).strip():
                fence = None
                continue
        if fence is None:
            yield number, line
    if fence is not None:
        fail(f"{name}: unclosed fenced code block")


def check_link(target, name, number, pages):
    path = urlsplit(target)
    if path.scheme or path.netloc or target.startswith("#"):
        return
    slug = unquote(path.path).removesuffix(".md")
    if slug not in pages:
        fail(f"{name}:{number}: unknown Wiki page {target}")


def main():
    if not DOCS.is_dir():
        fail("Missing docs directory")
    unexpected = [
        p.name for p in DOCS.iterdir()
        if not p.is_file() or (p.suffix != ".md" and p.name not in {"LICENSE", "NOTICE"})
    ]
    if unexpected:
        fail("Non-Wiki content in docs: " + ", ".join(sorted(unexpected)))
    pages = {p.stem: p for p in DOCS.glob("*.md")}
    if not {"Home", "_Sidebar", "License-and-Contributing"} <= pages.keys():
        fail("Missing Wiki home, sidebar or license guide")
    links = 0
    for name, page in pages.items():
        source = page.read_text(encoding="utf-8")
        if name != "_Sidebar" and not source.startswith("# "):
            fail(f"{name}: page must begin with a top-level title")
        for number, line in outside_fences(source, name):
            for target in PAGE_LINK.findall(line):
                check_link(target, name, number, pages)
                links += 1
            for target in WIKI_LINK.findall(line):
                check_link(target.split("|")[-1], name, number, pages)
                links += 1
    for name in ("LICENSE", "NOTICE"):
        if (DOCS / name).read_bytes() != (ROOT / name).read_bytes():
            fail(f"{name}: Wiki copy differs from repository root")
    print(f"PASS: {len(pages)} Wiki Markdown pages, {links} links, consistent LICENSE and NOTICE.")


if __name__ == "__main__":
    main()
