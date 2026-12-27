#!/usr/bin/env python3
"""Verify a host's staged MyKit snapshot against its lock, offline and read-only.

Git blob IDs, not raw checkout bytes, are compared so Windows autocrlf works.
Locked inputs must also be clean in the working tree; no network or source repo is needed.
"""
import argparse
import json
import re
import subprocess
import sys
from pathlib import Path

SOURCE = "z2846852/mykit"
LOCK = "mykit-components.lock.json"
SHA = re.compile(r"[0-9a-f]{40}\Z")


class Invalid(ValueError):
    pass


def require(ok, why):
    if not ok:
        raise Invalid(why)


def unique(pairs):
    obj = {}
    for key, value in pairs:
        require(key not in obj, "duplicate JSON key")
        obj[key] = value
    return obj


def rel(value):
    require(isinstance(value, str) and value and "\\" not in value
            and not any(p in ("", ".", "..", ".git") for p in value.split("/"))
            and not any(ord(c) < 32 for c in value), "invalid relative path")
    return value


def oid(value):
    require(isinstance(value, str) and SHA.fullmatch(value), "expected full Git blob or commit ID")
    return value


def git(root, *args):
    return subprocess.check_output(["git", *args], cwd=root, stderr=subprocess.PIPE)


def check(root: Path, required_legacy=()):
    root = Path(git(root, "rev-parse", "--show-toplevel").decode().strip())
    # Read staged blobs, never follow file-system symlinks from a lock.
    index = {}
    for entry in git(root, "ls-files", "--stage", "-z").split(b"\0"):
        if not entry:
            continue
        meta, path = entry.split(b"\t", 1)
        mode, sha, stage = meta.decode("ascii").split()
        index[path.decode("utf-8", "surrogateescape")] = (mode, sha, stage)
    used = set()

    def tracked(path):
        rec = index.get(path)
        require(rec and rec[0] in {"100644", "100755"} and rec[2] == "0",
                f"missing, unmerged or not a regular tracked file: {path}")
        used.add(path)
        return rec[1]

    def document(path):
        obj = json.loads(git(root, "cat-file", "blob", tracked(path)), object_pairs_hook=unique)
        require(isinstance(obj, dict) and obj.get("source") == SOURCE, f"unexpected source: {path}")
        return obj

    lock = document(LOCK)
    files = lock.get("files")
    require(type(lock.get("schema")) is int and lock["schema"] == 1 and isinstance(files, dict) and files,
            f"missing or invalid file map: {LOCK}")
    for dest, pin in files.items():
        rel(dest)
        require(isinstance(pin, dict), "invalid snapshot row")
        rel(pin.get("source"))
        oid(pin.get("commit"))
        upstream = oid(pin.get("sha"))
        mode = pin.get("mode", "exact")
        require(mode in {"exact", "local-overlay"}, f"unrecognized snapshot mode: {dest}")
        expected = oid(pin.get("overlayBlobSha")) if mode == "local-overlay" else upstream
        require(tracked(dest) == expected, f"snapshot drift: {dest}")

    legacy_files = {f"mykit-{x}.lock.json" for x in ("update", "calendar")}
    # Some hosts never adopted both legacy locks. An adopter can require its own.
    need = {f"mykit-{x}.lock.json" for x in required_legacy}
    for name in sorted(need | (legacy_files & index.keys())):
        legacy = document(name)
        oid(legacy.get("commit"))
        rows = legacy.get("files", [legacy])
        require(isinstance(rows, list) and rows, f"empty legacy lock: {name}")
        seen = set()
        for row in rows:
            require(isinstance(row, dict), f"invalid legacy row: {name}")
            dest = rel(row.get("destination"))
            require(dest not in seen, f"duplicate legacy destination: {name}")
            seen.add(dest)
            pin = files.get(dest)
            require(pin and pin["sha"] == oid(row.get("sha")) and pin["source"] == rel(row.get("sourcePath")),
                    f"legacy and component locks disagree: {name} / {dest}")
    dirty = subprocess.run(["git", "--literal-pathspecs", "diff", "--quiet", "--no-ext-diff",
                            "--no-textconv", "--", *sorted(used)], cwd=root).returncode
    require(dirty == 0, "locked worktree files differ from the index; stage the intended snapshot first")
    return len(files)


def main():
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("--root", type=Path, default=Path.cwd())
    p.add_argument("--require-legacy", action="append", choices=("calendar", "update"), default=[])
    args = p.parse_args()
    try:
        count = check(args.root, args.require_legacy)
    except Invalid as exc:
        print(f"MyKit snapshot FAIL: {exc}", file=sys.stderr)
        return 1
    except (OSError, ValueError, subprocess.SubprocessError):
        print("MyKit snapshot FAIL: unable to read Git index or lock", file=sys.stderr)
        return 1
    print(f"MyKit snapshot OK: {count} pinned files")
    return 0


if __name__ == "__main__":
    sys.exit(main())
