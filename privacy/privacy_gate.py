#!/usr/bin/env python3
"""Offline, incremental privacy guard. Never prints matching values."""
import argparse
import hashlib
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parent
ZERO = re.compile(r"^0+$")
PRIVATE_PATH = re.compile(r"(^|/)(?:myhealthdata|healthdata|private_data|raw_inbox|medical_records|lab_history|health_records|personal_data|data/(?!demo(?:/|$)|synthetic(?:/|$)))[^/]*(?:/|$)", re.I)
PRIVATE_FILE = re.compile(r"(?:^|[/_.-])(?:lab[_-]?history|health[_-]?records?|medical[_-]?reports?|patient[_-]?data|体检报告|身份证|病历)(?:[/_.-]|$)", re.I)
BINARY = {".pdf", ".doc", ".docx", ".xls", ".xlsx", ".csv", ".db", ".sqlite", ".sqlite3", ".jpg", ".jpeg", ".png", ".webp", ".heic", ".gif", ".bmp", ".tiff", ".wav", ".mp3", ".m4a", ".aac", ".ogg", ".flac", ".amr", ".mp4", ".mov", ".avi", ".zip", ".7z", ".rar", ".tar", ".gz", ".apk", ".btpatch", ".p12", ".jks", ".keystore", ".pem", ".key"}
SECRET = re.compile(rb"(?:gh[pousr]_[A-Za-z0-9]{30,}|github_pat_[A-Za-z0-9_]{40,}|-----BEGIN (?:[A-Z ]+ )?PRIVATE KEY-----|(?:AKIA|ASIA)[A-Z0-9]{16}|sk-(?:proj-)?[A-Za-z0-9_-]{32,})")
IDENTITY = re.compile(rb'(?i)["\x27]?(?:id_card|identity_number|national_id|passport_number|phone_number|mobile_number|home_address|patient_name|real_name)["\x27]?\s*[:=]\s*["\x27][^"\x27\r\n]{4,}')
HEALTH = re.compile(rb'(?i)["\x27](weight_kg|height_cm|body_fat_pct|muscle_mass_kg|waist_cm|chest_cm|hip_cm|bmr_kcal|ldl(?:_c)?|hdl(?:_c)?|hba1c|triglycerides?|glucose|insulin|systolic|diastolic|load_kg|reps)["\x27]\s*:\s*-?\d+(?:\.\d+)?')
DATE = re.compile(rb'\b20\d{2}-\d{2}-\d{2}\b')
MAX_BYTES = 8 * 1024 * 1024
LEGACY_SIGNING = "signing/bodytrace-release.p12.b64"
WAIVABLE = {"HEALTH_OR_TRAINING_VALUES", "UNAPPROVED_MEDIA_OR_DATA", "UNAPPROVED_BINARY", "LEGACY_SIGNING_MATERIAL"}
LFS = b"version https://git-lfs.github.com/spec/v1\n"
EXTRA_PRIVATE_DIRS = {"private-data", "exports", "backups", "recordings", "local-cache", "health-data", "my-health-data"}

def git(*args):
    return subprocess.check_output(["git", *args], stderr=subprocess.PIPE)

def validate_policy(policy):
    if not isinstance(policy, dict) or policy.get("version") != 2:
        raise ValueError("Expected policy version 2")
    entries = policy.get("allow_blobs")
    if not isinstance(entries, dict):
        raise ValueError("Invalid allow_blobs")
    for path, entry in entries.items():
        if not isinstance(path, str) or not isinstance(entry, dict):
            raise ValueError("Invalid allowlist entry")
        oid, rules = entry.get("blob_id"), entry.get("rule_ids")
        if not isinstance(oid, str) or not re.fullmatch(r"[0-9a-f]{40}|[0-9a-f]{64}", oid):
            raise ValueError("Invalid allowlist blob")
        if not isinstance(rules, list) or not rules or any(not isinstance(x, str) or x not in WAIVABLE for x in rules):
            raise ValueError("Invalid or nonwaivable rule")
        if "HEALTH_OR_TRAINING_VALUES" in rules and not path.startswith("data/demo/"):
            raise ValueError("Health fixture exceptions restricted to reviewed Demo paths")
        if "LEGACY_SIGNING_MATERIAL" in rules and path != LEGACY_SIGNING:
            raise ValueError("Invalid legacy signing exception")
        if not isinstance(entry.get("reason"), str) or not entry["reason"].strip():
            raise ValueError("Missing review reason")


def waived(path, oid, rule, policy):
    entry = policy.get("allow_blobs", {}).get(path, {})
    return rule in WAIVABLE and entry.get("blob_id") == oid and rule in entry.get("rule_ids", [])


def private_path(path):
    path = path.replace("\\", "/")
    name = PurePosixPath(path).name.lower()
    return bool(PRIVATE_PATH.search(path) or PRIVATE_FILE.search(path)
                or EXTRA_PRIVATE_DIRS.intersection(part.lower() for part in PurePosixPath(path).parts[:-1])
                or name == ".env" or (name.startswith(".env.") and name != ".env.example"))


def inspect(path, oid, data, policy):
    path = path.replace("\\", "/")
    suffix = PurePosixPath(path).suffix.lower()
    if private_path(path):
        return "PRIVATE_DATA_PATH"
    if len(data) > MAX_BYTES:
        return "UNREVIEWED_LARGE_FILE"
    if data.startswith(LFS) or data.startswith(LFS.replace(b"\n", b"\r\n")):
        return "UNREVIEWED_LFS_POINTER"
    # Hard rules run even on an exact approved Demo/legacy blob.
    if SECRET.search(data):
        return "CREDENTIAL_PATTERN"
    if IDENTITY.search(data):
        return "PERSONAL_IDENTITY_FIELD"
    rules = []
    if path == LEGACY_SIGNING:
        rules.append("LEGACY_SIGNING_MATERIAL")
    if suffix in BINARY:
        rules.append("UNAPPROVED_MEDIA_OR_DATA")
    if b"\x00" in data:
        rules.append("UNAPPROVED_BINARY")
    else:
        try:
            data.decode("utf-8")
        except UnicodeDecodeError:
            rules.append("UNAPPROVED_BINARY")
    matches = {m.group(1).lower() for m in HEALTH.finditer(data)}
    if matches and (suffix in {".json", ".jsonl", ".csv", ".tsv", ".yaml", ".yml"} or len(matches) >= 2 or DATE.search(data)):
        rules.append("HEALTH_OR_TRAINING_VALUES")
    return next((rule for rule in rules if not waived(path, oid, rule, policy)), None)


def paths(raw):
    return [os.fsdecode(x) for x in raw.split(b"\0") if x]

def tree_entries(commit, names):
    for path in names:
        raw = git("ls-tree", "-z", commit, "--", ":(literal)" + path)
        for line in raw.split(b"\0"):
            if not line:
                continue
            meta, name = line.split(b"\t", 1)
            mode, kind, oid = meta.decode().split()
            if kind == "blob":
                yield os.fsdecode(name), oid, mode
            elif kind == "commit":
                yield os.fsdecode(name), oid, "160000"

def staged_entries():
    for path in paths(git("diff", "--cached", "--name-only", "--diff-filter=ACMRT", "-z")):
        for line in git("ls-files", "--stage", "-z", "--", ":(literal)" + path).split(b"\0"):
            if not line:
                continue
            meta, name = line.split(b"\t", 1)
            mode, oid, stage = meta.decode().split()
            if stage != "0":
                raise ValueError("Unmerged index")
            yield os.fsdecode(name), oid, mode

def range_entries(base, head):
    head = git("rev-parse", "--verify", head + "^{commit}").decode().strip()
    args = [head]
    if not ZERO.fullmatch(base):
        base = git("rev-parse", "--verify", base + "^{commit}").decode().strip()
        args += ["^" + base]
    for commit in git("rev-list", *args).decode().splitlines():
        yield "@commit-message/" + commit, commit, "message"
        names = paths(git("diff-tree", "--root", "-m", "--no-commit-id", "-r", "--name-only", "--diff-filter=ACMRT", "-z", commit))
        yield from tree_entries(commit, dict.fromkeys(names))

def push_entries(remote, stream):
    for line in stream:
        local_ref, local, remote_ref, old = line.split()
        if ZERO.fullmatch(local):
            continue
        if ZERO.fullmatch(old):
            # New branch/tag: scan all commits not already in known remote refs.
            local = git("rev-parse", "--verify", local + "^{commit}").decode().strip()
            known = git("for-each-ref", "--format=%(objectname)", "refs/remotes/" + remote + "/").decode().splitlines()
            for commit in git("rev-list", local, "--not", *known).decode().splitlines():
                yield "@commit-message/" + commit, commit, "message"
                names = paths(git("diff-tree", "--root", "-m", "--no-commit-id", "-r", "--name-only", "--diff-filter=ACMRT", "-z", commit))
                yield from tree_entries(commit, dict.fromkeys(names))
        else:
            yield from range_entries(old, local)

def scan(entries, policy):
    seen = set()
    failures = 0
    for path, oid, mode in entries:
        key = (path, oid)
        if key in seen:
            continue
        seen.add(key)
        if mode == "message":
            rule = inspect(path, oid, git("show", "-s", "--format=%B", oid), {})
        elif mode in {"120000", "160000"}:
            rule = "UNREVIEWED_LINK_OR_SUBMODULE"
        elif private_path(path):
            rule = "PRIVATE_DATA_PATH"
        elif int(git("cat-file", "-s", oid)) > MAX_BYTES:
            rule = "UNREVIEWED_LARGE_FILE"
        else:
            rule = inspect(path, oid, git("cat-file", "blob", oid), policy)
        if rule:
            failures += 1
            path_id = hashlib.sha256(os.fsencode(path)).hexdigest()[:16]
            print("PRIVACY_GATE_FAILED " + rule + " path_id=" + path_id, file=sys.stderr)
    return 1 if failures else 0

def self_test():
    import tempfile
    import time
    def check(path, data, expected, policy=None):
        actual = inspect(path, "a" * 40, data, policy or {})
        assert actual == expected, (path, expected, actual)
    check("src/main.py", b"def hello(): pass\n", None)
    check("app/records.json", b'{"weight_' + b'kg": 42}', "HEALTH_OR_TRAINING_VALUES")
    check("app/assets/lab_history.json", b"{}", "PRIVATE_DATA_PATH")
    check("data/daily/record.json", b"{}", "PRIVATE_DATA_PATH")
    check("app/photo.jpg", b"not a real image", "UNAPPROVED_MEDIA_OR_DATA")
    check("src/config.py", b"ghp_" + b"A" * 36, "CREDENTIAL_PATTERN")
    demo = {"version": 2, "allow_blobs": {"data/demo/old.json": {
        "blob_id": "a"*40, "rule_ids": ["HEALTH_OR_TRAINING_VALUES"], "reason": "synthetic test"}}}
    validate_policy(demo)
    check("data/demo/old.json", b'{"weight_' + b'kg": 42}', None, demo)
    check("data/demo/renamed.json", b'{"weight_' + b'kg": 42}', "HEALTH_OR_TRAINING_VALUES", demo)
    check("data/demo/old.json", b'{"weight_' + b'kg": 42}' + b"ghp_" + b"A"*36, "CREDENTIAL_PATTERN", demo)
    check("data/demo/old.json", b'{"patient_' + b'name": "Synthetic Person"}', "PERSONAL_IDENTITY_FIELD", demo)
    changed = {"allow_blobs": {"data/demo/old.json": {"blob_id": "b"*40, "rule_ids": ["HEALTH_OR_TRAINING_VALUES"]}}}
    check("data/demo/old.json", b'{"weight_' + b'kg": 42}', "HEALTH_OR_TRAINING_VALUES", changed)
    check("exports/example.txt", b"synthetic", "PRIVATE_DATA_PATH")
    check(".env.local", b"synthetic", "PRIVATE_DATA_PATH")
    check(".env.example", b"EXAMPLE=placeholder", None)
    check("src/model.dat", LFS, "UNREVIEWED_LFS_POINTER")
    check("src/model.dat", bytes([255, 254]), "UNAPPROVED_BINARY")
    check(LEGACY_SIGNING, b"synthetic", "LEGACY_SIGNING_MATERIAL")
    try:
        validate_policy({"version": 2, "allow_blobs": {"x": {"blob_id": "a"*40, "rule_ids": ["CREDENTIAL_PATTERN"], "reason": "test"}}})
    except ValueError:
        pass
    else:
        raise AssertionError("Hard-rule exemption accepted")
    old = os.getcwd()
    with tempfile.TemporaryDirectory() as d:
        try:
            os.chdir(d)
            git("init", "-q")
            git("config", "user.name", "Privacy Gate Test")
            git("config", "user.email", "test@example.invalid")
            Path("safe.py").write_text("pass\n")
            git("add", ".")
            git("commit", "-qm", "baseline")
            base = git("rev-parse", "HEAD").decode().strip()
            Path("sample.json").write_bytes(b'{"weight_' + b'kg": 42}')
            git("add", ".")
            assert scan(staged_entries(), {}) == 1
            git("commit", "-qm", "test addition")
            git("rm", "-q", "sample.json")
            git("commit", "-qm", "test removal")
            assert scan(range_entries(base, "HEAD"), {}) == 1
            git("reset", "--hard", base)
            git("commit", "--allow-empty", "-qm", "test " + "ghp_" + "A"*36)
            assert scan(range_entries(base, "HEAD"), {}) == 1
            git("reset", "--hard", base)
            Path("safe.py").write_text("pass\n# changed\n")
            git("add", ".")
            start = time.perf_counter()
            assert scan(staged_entries(), {}) == 0
            print("Privacy Gate self-test PASS; sample clean staged scan %.1f ms" % ((time.perf_counter()-start)*1000))
        finally:
            os.chdir(old)

def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--policy", type=Path, default=ROOT / "policy.json")
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--staged", action="store_true")
    group.add_argument("--range", nargs=2, metavar=("BASE", "HEAD"))
    group.add_argument("--pre-push", metavar="REMOTE")
    group.add_argument("--snapshot", metavar="COMMIT")
    group.add_argument("--commit-message", type=Path, metavar="FILE")
    group.add_argument("--self-test", action="store_true")
    args = parser.parse_args()
    if args.self_test:
        self_test()
        return 0
    try:
        policy = json.loads(args.policy.read_text(encoding="utf-8"))
        validate_policy(policy)
        if args.commit_message is not None:
            rule = inspect("@commit-message", "", args.commit_message.read_bytes(), {})
            if rule:
                print("PRIVACY_GATE_FAILED " + rule + " commit-message", file=sys.stderr)
                return 1
            return 0
        os.chdir(git("rev-parse", "--show-toplevel").decode().strip())
        if not args.staged and git("rev-parse", "--is-shallow-repository").strip() == b"true":
            raise ValueError("Incomplete shallow history")
        if args.staged:
            entries = staged_entries()
        elif args.range:
            entries = range_entries(*args.range)
        elif args.pre_push:
            entries = push_entries(args.pre_push, sys.stdin)
        else:
            entries = tree_entries(args.snapshot, paths(git("ls-tree", "-r", "--name-only", "-z", args.snapshot)))
        return scan(entries, policy)
    except (OSError, ValueError, subprocess.CalledProcessError, TypeError, AttributeError, KeyError) as exc:
        print("PRIVACY_GATE_ERROR: scan unavailable (" + type(exc).__name__ + "); refusing to continue", file=sys.stderr)
        return 2

if __name__ == "__main__":
    sys.exit(main())
