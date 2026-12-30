#!/usr/bin/env python3
"""Offline *wiring* check for host snapshots, not a version-history or Android UI test."""
import argparse
import re
from pathlib import Path


def code_only(source):
    """Remove Kotlin/Java comments and string contents, preserving useful boundaries.
    Kotlin block comments nest. Quoted source examples never count as a callable hook.
    """
    parts = []
    i = 0
    while i < len(source):
        if source.startswith("//", i):
            j = source.find("\n", i)
            i = len(source) if j < 0 else j
            parts.append(" ")
        elif source.startswith("/*", i):
            level, i = 1, i + 2
            while i < len(source) and level:
                if source.startswith("/*", i):
                    level += 1; i += 2
                elif source.startswith("*/", i):
                    level -= 1; i += 2
                else:
                    i += 1
            parts.append(" ")
        elif source.startswith('"""', i):
            j = source.find('"""', i + 3)
            i = len(source) if j < 0 else j + 3
            parts.append('""')
        elif source[i] in ("'", '"'):
            q = source[i]
            i += 1
            while i < len(source):
                c = source[i]; i += 1
                if c == "\\":
                    i += 1
                elif c == q:
                    break
            parts.append('""')
        else:
            parts.append(source[i]); i += 1
    return "".join(parts)


def blocks(source, pattern):
    """Balanced method bodies in the current Java/Kotlin host; ignore call-site text."""
    for match in re.finditer(pattern, source):
        start = match.end()
        depth = 1
        for pos in range(start, len(source)):
            depth += (source[pos] == "{") - (source[pos] == "}")
            if not depth:
                yield source[start:pos]
                break


def call(source, name, *, member=False):
    prefix = r"(?:\?*\.\s*)" if member else r"\b"
    return re.search(prefix + name + r"\s*\(\s*\)", source) is not None


def check_updater(path):
    code = code_only(path.read_text(encoding="utf-8"))
    for name in ("recordInstalledVersion", "versionSummary"):
        # These are host-facing zero-argument hooks. Do not prescribe widget names,
        # preference keys, exact labels, or how the state is stored.
        if not re.search(r"\bfun\s+" + name + r"\s*\(\s*\)\s*(?::\s*[\w.?<>]+\s*)?[={]", code):
            raise SystemExit(f"{path}: missing implemented updater hook {name}()")
    caller = re.sub(r"\bfun\s+versionSummary\s*\(\s*\)", "", code)
    if not call(caller, "versionSummary"):
        raise SystemExit(f"{path}: no update UI call site for versionSummary()")


def check_host(paths):
    sources = [code_only(p.read_text(encoding="utf-8")) for p in paths]
    # Match method declarations, not super.onCreate(), comments or unrelated methods.
    lifecycle = r"\b(?:fun|void)\s+onCreate\s*\([^)]*\)\s*(?:throws\s+[\w.,\s]+)?\{"
    if not any(call(body, "recordInstalledVersion", member=True)
               for source in sources for body in blocks(source, lifecycle)):
        raise SystemExit("no installed-version hook in host onCreate")
    if not any(call(source, "versionSummary", member=True) for source in sources):
        raise SystemExit("no installed-version summary call in host")
    return True


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--updater", type=Path, action="append", required=True)
    host=p.add_mutually_exclusive_group()
    host.add_argument("--host", type=Path)
    host.add_argument("--host-root", type=Path)
    a = p.parse_args()
    for path in a.updater:
        check_updater(path)
    if a.host or a.host_root:
        check_host([a.host] if a.host else [f for f in a.host_root.rglob("*") if f.suffix in (".kt", ".java")])
    print("Installed-version source wiring present. Runtime history and UI: not verified by this check.")
