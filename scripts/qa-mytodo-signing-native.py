#!/usr/bin/env python3
"""Synthetic My Plan signing UX smoke. Requires an offline disposable Android emulator.

Does not open browsers, read clipboard contents, print credentials, or make GitHub changes.
Requires My Plan debug already installed; optional --upgrade-apk tests a synthetic upgrade.
"""
from argparse import ArgumentParser
import re
import struct
import zlib
from pathlib import Path
import subprocess
import time
from xml.etree import ElementTree as ET

PKG = "com.z2846852.mydev"
MAIN = PKG + "/.MainActivity"
GENERATOR = "My Todo 签名生成器"
START = "生成并保存"
EMPTY = "未生成签名"
SAVED = "已加密保存在本机"
CLEAR = "清除本工具的剪贴板"
FIELDS = ("MYTODO_KEYSTORE_B64", "MYTODO_KEY_PASSWORD", "MYTODO_SIGNER_SHA256")
CLIPS = [f"复制 {kind}：{field}" for field in FIELDS for kind in ("Name", "Value")]

parser = ArgumentParser(description=__doc__)
parser.add_argument("--serial", required=True)
parser.add_argument("--adb", default="adb")
parser.add_argument("--disposable", action="store_true", required=True)
parser.add_argument("--upgrade-apk", type=Path, help="Optional strictly newer My Plan debug APK, tested only on this disposable emulator")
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


def app_launch():
    launch = adb("shell", "am", "start", "-W", "-n", MAIN)
    if not re.search(r"(?m)^Status:\s*ok\s*$", launch):
        raise QAFailure("My Plan launcher did not report a successful activity start")
    wait_for("设置")

def open_signer():
    click("设置", scrolls=0)
    wait_for(GENERATOR)
    click(GENERATOR, scrolls=1)

def public_fingerprint(root):
    values = {node.get("text", "").strip() for node in root.iter("node")
              if node.get("package") == PKG and re.fullmatch(r"[0-9a-f]{64}", node.get("text", "").strip())}
    if len(values) != 1:
        raise QAFailure("exactly one public certificate fingerprint was not visibly present")
    return next(iter(values))

def one_png_screen_has_app_pixels():
    # Called before copying any credentials, after accessibility proved only a
    # public fingerprint is visible. No screenshot file or pixel data is logged.
    try:
        r = subprocess.run([args.adb, "-s", args.serial, "exec-out", "screencap", "-p"],
                           capture_output=True, check=True, timeout=25)
    except (OSError, subprocess.SubprocessError) as e:
        raise QAFailure("Android did not allow app screenshot") from e
    src = r.stdout
    if not src.startswith(b"\x89PNG\r\n\x1a\n"):
        raise QAFailure("screenshot was denied or not PNG")
    p=8
    data=[]
    w=h=depth=color=interlace=0
    while p+12<=len(src):
        n, tag=struct.unpack_from(">I4s",src,p)
        p+=8
        chunk=src[p:p+n]
        p+=n+4
        if len(chunk)!=n:
            raise QAFailure("truncated screenshot")
        if tag==b"IHDR":
            w,h,depth,color,_,_,interlace=struct.unpack(">IIBBBBB",chunk)
        elif tag==b"IDAT":
            data.append(chunk)
        elif tag==b"IEND":
            break
    bpp={0:1,2:3,4:2,6:4}.get(color)
    if w<240 or h<320 or not bpp or depth!=8 or interlace:
        raise QAFailure("screenshot did not have the expected screen RGB/grayscale format")
    raw=zlib.decompress(b"".join(data))
    row_width=w*bpp
    if len(raw)!=(row_width+1)*h:
        raise QAFailure("screenshot has invalid scanline length")
    previous=bytearray(row_width)
    central=set()
    for y in range(h):
        pos=y*(row_width+1)
        kind=raw[pos]
        row=bytearray(raw[pos+1:pos+1+row_width])
        for x in range(row_width):
            a=row[x-bpp] if x>=bpp else 0
            b=previous[x]
            c=previous[x-bpp] if x>=bpp else 0
            if kind==0:
                break
            if kind==1: add=a
            elif kind==2: add=b
            elif kind==3: add=(a+b)//2
            elif kind==4:
                predictor=a+b-c
                pa,pb,pc=abs(predictor-a),abs(predictor-b),abs(predictor-c)
                add=a if pa<=pb and pa<=pc else (b if pb<=pc else c)
            else: raise QAFailure("unsupported screenshot scanline filter")
            row[x]=(row[x]+add)&255
        if h//7<y<h*6//7 and y%max(1,h//80)==0:
            for xx in range(w//12,w*11//12,max(1,w//100)):
                visible=row[xx*bpp:xx*bpp+(3 if color in (2,6) else 1)]
                central.add(tuple(v//12 for v in visible))
        previous=row
    if len(central)<4:
        raise QAFailure("app area of screenshot was blank or protected")

def version_code():
    raw=adb("shell","dumpsys","package",PKG)
    found=re.search(r"(?m)^\s*versionCode=([0-9]+)\b",raw)
    if not found:
        raise QAFailure("could not read installed QA app version")
    return int(found.group(1))

clipboard_maybe_owned = False
try:
    if not any(adb("shell", "getprop", p).strip()=="1" for p in ("ro.kernel.qemu","ro.boot.qemu")):
        raise QAFailure("selected adb target is not an emulator")
    if adb("shell","getprop","sys.boot_completed").strip()!="1":
        raise QAFailure("Android guest is not fully booted")
    if not adb("shell","run-as",PKG,"id",allow_fail=True).strip():
        raise QAFailure("the My Plan debug app must already be installed in this disposable guest")
    # Wi-Fi state persists an airplane-disabled value (3) on some Android images.
    # Await the actual service transition, then check the radio state, not only one integer.
    until = time.monotonic()+35
    while True:
        airplane = adb("shell","settings","get","global","airplane_mode_on").strip()
        wifi_setting = adb("shell","settings","get","global","wifi_on").strip()
        wifi_state = adb("shell","cmd","wifi","status",allow_fail=True).casefold()
        wifi_off = re.search(r"wi-?fi\s+is\s+disabled",wifi_state) is not None
        wifi_enabled = re.search(r"wi-?fi\s+is\s+enabled",wifi_state) is not None
        if airplane=="1" and (wifi_off or (not wifi_enabled and wifi_setting in ("0","3"))):
            break
        if time.monotonic()>=until:
            raise QAFailure(
                "offline precondition not achieved; airplane enabled="
                +str(airplane=="1")+"; settings Wi-Fi radio off="+str(wifi_setting in ("0","3"))
                +"; Wi-Fi service reports disabled="+str(wifi_off))
        time.sleep(1)
    print("PASS: offline Android guest confirmed")
    app_launch()
    open_signer()
    first=wait_for(EMPTY)
    if any(named(first,x,enabled=True) for x in CLIPS if x.startswith("复制 Value")):
        raise QAFailure("secret-value copy control enabled before signing key generation")
    click(START)
    result=wait_for(SAVED,seconds=140)
    expected=public_fingerprint(result)
    if named(result,START,enabled=True):
        raise QAFailure("generation control still allows replacement of a stored identity")
    one_png_screen_has_app_pixels()
    print("PASS: native Settings, one-click generation, no exposed secret, screenshot has visible app pixels")
    for label in CLIPS:
        clipboard_maybe_owned=True
        click(label)
        tree()
    click(CLEAR)
    clipboard_maybe_owned=False
    print("PASS: six independent Name/Value controls and clipboard clear traversed; no clipboard values read")
    adb("shell","input","keyevent","KEYCODE_BACK")
    wait_for("设置")
    adb("shell","am","force-stop",PKG)
    app_launch()
    open_signer()
    resumed=wait_for(SAVED)
    if public_fingerprint(resumed)!=expected or named(resumed,START,enabled=True):
        raise QAFailure("stored identity changed or offered replacement after force-stop")
    print("PASS: same public signing identity after force-stop; no regeneration or prompt")
    if args.upgrade_apk is not None:
        prior=version_code()
        path=args.upgrade_apk.resolve(strict=True)
        if path.suffix!=".apk":
            raise QAFailure("optional upgrade file must be a My Plan debug APK")
        adb("install","-r",str(path),timeout=120)
        if version_code()<=prior or not adb("shell","run-as",PKG,"id",allow_fail=True).strip():
            raise QAFailure("optional in-place install was not a strictly newer debuggable My Plan")
        adb("shell","am","force-stop",PKG)
        app_launch()
        open_signer()
        if public_fingerprint(wait_for(SAVED))!=expected:
            raise QAFailure("signing identity changed across in-place APK upgrade")
        print("PASS: same public signing identity across inclusive synthetic APK upgrade")
except (QAFailure, OSError, zlib.error, struct.error) as e:
    if clipboard_maybe_owned:
        try: click(CLEAR)
        except QAFailure: pass
    raise SystemExit("SMOKE NOT VERIFIED: "+str(e))

