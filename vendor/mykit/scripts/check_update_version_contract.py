#!/usr/bin/env python3
"""Fail CI if the shared updater loses its installed-version UI or host startup hook."""
import argparse
from pathlib import Path

def check_updater(path):
    s = path.read_text(encoding="utf-8")
    for fragment in ("fun recordInstalledVersion()", "fun versionSummary()", "versionInfo?.text=versionSummary()", "versionInfo=TextView(activity)", "上次版本：", "当前版本：", "observed_version", "previous_version"):
        if fragment not in s:
            raise SystemExit(f"{path}: missing update UX contract: {fragment}")

if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--updater", type=Path, action="append", required=True)
    p.add_argument("--host", type=Path)
    a = p.parse_args()
    for path in a.updater:
        check_updater(path)
    if a.host:
        s = a.host.read_text(encoding="utf-8")
        if ".recordInstalledVersion()" not in s or ".versionSummary()" not in s:
            raise SystemExit(f"{a.host}: missing installed-version startup or settings integration")
    print("Installed version UX contract OK")
