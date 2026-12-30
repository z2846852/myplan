#!/usr/bin/env python3
"""Offline exhaustive-ish APK delta fixture suite, independent of GitHub."""
from pathlib import Path
import struct
import zlib
import random
import sys
sys.path.insert(0,str(Path(__file__).resolve().parent))
from apk_delta import MAGIC, patch_bytes, apply_patch, sha

rng=random.Random(20261122)
def noise(n):
    return rng.randbytes(n)

cases=[
    (b"",b"abc"),
    (b"abc",b""),
    (b"abc"*1400,b"abc"*1400),
    (noise(25000),noise(25000)),
    (bytes(range(256))*200,
     b"INSERT"+bytes(range(256))*200+b"END"),
    (b"A"*13000+b"B"*60000+b"C"*20000,
     b"A"*13000+b"X"*118+b"B"*60000+b"C"*20000),
]
large=noise(1_200_000)
cases.append((large,large[:23333]+b"NEW"*1400+large[23333:]+b"EXTRA"))
cases.append((large,large[:45455]+large[56999:]))
base=Path("build/delta_test")
base.mkdir(parents=True,exist_ok=True)
for index,(old,new) in enumerate(cases):
    data=patch_bytes(old,new)
    assert apply_patch(old,data)==new, f"Roundtrip case {index}"
    if index==len(cases)-2:
        (base/"old.apk").write_bytes(old)
        (base/"new.apk").write_bytes(new)
        (base/"update.btpatch").write_bytes(data)
        patch=bytearray(data)
        patch[len(patch)//2]^=0xff
        (base/"bad.btpatch").write_bytes(patch)
        (base/"missing-end.btpatch").write_bytes(data[:-1])
        (base/"trailing.btpatch").write_bytes(data+b"junk")
        wrong=bytearray(old)
        wrong[0]^=1
        (base/"wrong-base.apk").write_bytes(wrong)
    print(f"Delta test {index}: old={len(old)} new={len(new)} "
          f"patch={len(data)}",flush=True)
# Strict verification is part of the release producer, not just the Java
# installer. A matching output hash alone must not accept malformed framing.
def reject(old, data, reason):
    try:
        apply_patch(old, data)
    except (ValueError, zlib.error):
        return
    raise AssertionError(f"Malformed patch accepted: {reason}")

literal = patch_bytes(b"old", b"new")
assert apply_patch(b"old", literal)==b"new"
for description, invalid in (
    ("missing END",literal[:-1]),
    ("trailing bytes",literal+b"extra"),
    ("bad magic",b"INVALID!"+literal[8:]),
    ("short header",literal[:40]),
    ("truncated record",literal[:92]),
    ("premature END",literal[:88]+b"E"),
    ("unknown opcode",literal[:88]+b"X"+literal[89:]),
    ("bad target digest",literal[:56]+bytes(32)+literal[88:]),
    ("corrupt literal",literal[:97]+bytes(len(literal)-98)+b"E"),
):
    reject(b"old",invalid,description)
reject(b"bad",literal,"same-size wrong base")
old=b"A"*8192
copy=patch_bytes(old,old)
assert copy[88:89]==b"C"
reject(old,copy[:89]+struct.pack(">QI",8192,1)+copy[101:],"out-of-bounds copy")
reject(old,copy[:89]+struct.pack(">QI",0,0)+copy[101:],"zero-length copy")
reject(old,copy[:89]+struct.pack(">QI",0,8191)+copy[101:],"wrong reconstructed length")
print("Python APK delta fixtures: all passed (8 roundtrip + 13 malformed/base negative cases)")
