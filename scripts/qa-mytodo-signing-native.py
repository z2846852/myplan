#!/usr/bin/env python3
"""Synthetic My Plan signing UX smoke. Requires an offline disposable Android emulator.

Does not install APKs, open browsers, read clipboard contents, print credentials,
or make any GitHub changes. Requires the CI debug My Plan APK already installed.
"""
from argparse import ArgumentParser
import re
import subprocess
import time
from xml.etree import ElementTree as ET

PKG = "com.z2846852.mydev"
MAIN = PKG + "/.MainActivity"
GENERATOR = "My Todo 签名生成器"
START = "生成首套 My Todo 签名"
CONFIRM = "确认生成"
BASE64 = "复制签名库 Base64"
PASSWORD = "复制签名库密码"
FINGERPRINT = "复制公开 SHA-256 指纹"
CLEAR = "清除本工具的剪贴板内容"
CLOSE = "关闭生成器"
CLOSE_CONFIRM = "关闭并清除页面内容"

parser = ArgumentParser(description=__doc__)
parser.add_argument("--serial", required=True)
parser.add_argument("--adb", default="adb")
parser.add_argument("--disposable", action="store_true", required=True)
args = parser.parse_args()
if not re.fullmatch(r"(?:emulator-\d+|127\.0\.0\.1:\d+)", args.serial):
    parser.error("explicit emulator- or loopback-only serial required")

class QAFailure(Exception):
    pass

def adb(*parts, timeout=45, allow_fail=False):
    try:
        r = subprocess.run([args.adb, "-s", args.serial, *parts], capture_output=True,
                           text=True, errors="replace", timeout=timeout)
    except (OSError, subprocess.TimeoutExpired) as e:
        if allow_fail:
            return ""
        raise QAFailure("ADB unavailable or emulator command timed out") from e
    if r.returncode and not allow_fail:
        raise QAFailure("ADB command failed")
    return r.stdout

dump_ok = False

def tree():
    global dump_ok
    # Some Android shell versions do not permit UiAutomator to open /dev/stdout.
    # Keep this ephemeral inside the disposable guest and never log the XML.
    dump_path = "/data/local/tmp/myplan-qa-signing-window.xml"
    try:
        adb("shell", "uiautomator", "dump", "--compressed", dump_path, timeout=20, allow_fail=True)
        data = adb("exec-out", "cat", dump_path, timeout=8, allow_fail=True)
    finally:
        adb("shell", "rm", "-f", dump_path, timeout=8, allow_fail=True)
    left, right = data.find("<?xml"), data.rfind("</hierarchy>")
    if left < 0 or right < left:
        return None
    try:
        root = ET.fromstring(data[left:right+len("</hierarchy>")])
    except ET.ParseError:
        return None
    dump_ok = True
    for node in root.iter("node"):
        for attr in ("text", "content-desc"):
            value = node.get(attr, "").strip()
            # Fingerprints are 64 hex and intentionally public. Reject any display
            # of a whole signing password (48 URL-safe chars) or pkcs12 Base64.
            if re.fullmatch(r"[A-Za-z0-9_-]{48}", value) or re.fullmatch(r"[A-Za-z0-9+/]{200,}={0,2}", value):
                raise QAFailure("credential-shaped text appeared in UI; contents withheld")
    return root

def named(root, label, enabled=False):
    if root is None:
        return None
    hits = []
    for node in root.iter("node"):
        if node.get("package") != PKG or label not in (node.get("text"), node.get("content-desc")):
            continue
        if enabled and node.get("enabled") != "true":
            continue
        coords = [int(n) for n in re.findall(r"\d+", node.get("bounds", ""))]
        if len(coords) == 4 and coords[0] < coords[2] and coords[1] < coords[3]:
            hits.append((node.get("clickable") == "true", coords))
    return sorted(hits, key=lambda h: not h[0])[0][1] if hits else None

def wait_for(label, seconds=75):
    expiry = time.monotonic() + seconds
    while time.monotonic() < expiry:
        root = tree()
        hit = named(root, label)
        if hit:
            return root
        time.sleep(1)
    raise QAFailure("expected UI not visible: " + label + "; valid accessibility dump seen: " + str(dump_ok))

def scroll(root):
    if root is None:
        return
    for node in root.iter("node"):
        if node.get("package") != PKG or node.get("scrollable") != "true":
            continue
        coords = [int(n) for n in re.findall(r"\d+", node.get("bounds", ""))]
        if len(coords) == 4:
            x1,y1,x2,y2 = coords
            h = y2-y1
            x = (x1+x2)//2
            if h > 150:
                adb("shell", "input", "swipe", str(x), str(y1+int(h*.75)), str(x), str(y1+int(h*.28)), "400")
                return

def click(label, scrolls=5):
    for _ in range(scrolls+1):
        root = tree()
        coord = named(root, label, enabled=True)
        if coord:
            x1,y1,x2,y2 = coord
            adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
            time.sleep(.6)
            return
        scroll(root)
        time.sleep(.6)
    raise QAFailure("expected button not accessible: "+label)

clipboard_maybe_owned = False
try:
    if not any(adb("shell", "getprop", p).strip() == "1" for p in ("ro.kernel.qemu", "ro.boot.qemu")):
        raise QAFailure("selected adb target is not an emulator")
    if adb("shell", "getprop", "sys.boot_completed").strip() != "1":
        raise QAFailure("Android guest is not fully booted")
    if not adb("shell", "run-as", PKG, "id", allow_fail=True).strip():
        raise QAFailure("the My Plan debug app must already be installed in this disposable guest")
    if adb("shell", "settings", "get", "global", "airplane_mode_on").strip() != "1" or \
       adb("shell", "settings", "get", "global", "wifi_on").strip() != "0":
        raise QAFailure("set airplane mode on and Wi-Fi off before running this offline smoke")
    launch = adb("shell", "am", "start", "-W", "-n", MAIN)
    if not re.search(r"(?m)^Status:\s*ok\s*$", launch):
        raise QAFailure("My Plan launcher did not report a successful activity start")
    print("PASS: My Plan launcher reported a successful startup")
    wait_for("设置")
    click("设置", scrolls=0)
    wait_for(GENERATOR)
    click(GENERATOR, scrolls=1)
    root = wait_for("尚未生成")
    if named(root, BASE64) or named(root, PASSWORD):
        raise QAFailure("copy controls appeared before generation")
    print("PASS: native MainActivity → Settings → private signer, no existing result")
    click(START)
    wait_for(CONFIRM)
    click("取消", scrolls=0)
    wait_for("尚未生成")
    click(START)
    wait_for(CONFIRM)
    click(CONFIRM, scrolls=0)
    wait_for("生成完成。请先保存恢复副本，再配置 GitHub。", seconds=140)
    # Dumps are parsed in memory; the public fingerprint is the only value expected
    # to appear as text. Drive copy controls without reading clipboard payloads.
    click(BASE64)
    clipboard_maybe_owned = True
    tree()
    click(PASSWORD)
    tree()
    click(FINGERPRINT)
    tree()
    click(CLEAR)
    clipboard_maybe_owned = False
    print("PASS: offline confirmed generation, three copy controls, no credential text, dedicated clear action")
    click(CLOSE)
    wait_for(CLOSE_CONFIRM)
    click(CLOSE_CONFIRM, scrolls=0)
    wait_for("设置")
    click("设置", scrolls=0)
    wait_for(GENERATOR)
    click(GENERATOR, scrolls=1)
    root = wait_for("尚未生成")
    if named(root, BASE64) or named(root, PASSWORD):
        raise QAFailure("previous signing credentials appeared after reopening")
    print("PASS: exit confirmation and no prior result after reopen")
except QAFailure as e:
    if clipboard_maybe_owned:
        try:
            click(CLEAR)
        except QAFailure:
            pass
    raise SystemExit("SMOKE NOT VERIFIED: "+str(e))
