#!/usr/bin/env python3
"""Moves the app's Cronet pin (gradle.properties `vela.cronetVersion`) to a newer published build.

cronet-build.yml runs it on canary after publishing Chrome for Android stable to `cronet-runtime`:

  cronet-bump.py pick --assets <json> --stable <json> --soak-days <n>
      Prints "<version> <YYYY-MM-DD>" for the newest build that is on the release (the assets of
      `gh release view cronet-runtime --json assets`) and has been Chrome for Android stable (the
      rows of chromiumdash's fetch_releases) for at least <n> days, with the day it went stable.
      Prints nothing when none has. A version on the release that was never Android stable (one
      typed into a dispatch) is never picked. The newer builds still soaking go to stderr.

  cronet-bump.py check-aar <aar> <version> --sha256 <hex> [--sha256 <hex> ...]
      Exit 1 unless the file's SHA-256 equals every reference given (GitHub's digest of the release
      asset, the packed file's; a blank one is skipped, at least one is needed), the zip reads back
      whole, and it holds the jars, the manifest, the R8 rules and libcronet.<version>.so for each
      of the four ABIs, each an ELF file for that chip.

  cronet-bump.py bump <version> [--root <checkout>]
      When <version> is newer than the pin, rewrites the pin line and prints the commit subject.
      Prints nothing and changes nothing for the same or an older version: the pin never moves
      back. The claimed Chrome (calibration.json, else VelaConfig) only words the subject; a Cronet
      one major ahead of the claim is normal for the days before the claim moves, and
      check-chrome-ua.py passes it.

Tests: python3 scripts/test_cronet_bump.py
"""
import argparse
import hashlib
import importlib.util
import json
import re
import sys
import time
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
PIN = re.compile(r"^vela\.cronetVersion=(.*)$", re.M)
VERSION = re.compile(r"^\d+\.\d+\.\d+\.\d+$")
ASSET = re.compile(r"^cronet-(\d+\.\d+\.\d+\.\d+)\.aar$")
DAY = 86400
# ELF class (1 = 32-bit, 2 = 64-bit) and e_machine per ABI the app ships (build-cronet-aar.sh ABIS).
ABIS = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
NEEDED = ("classes.jar", "AndroidManifest.xml", "proguard.txt")
MIN_AAR = 10_000_000  # the workflow's size floor; a whole AAR is about 15 MB
MIN_LIB = 1_000_000  # each libcronet is 4 to 8 MB


def _ua():
    spec = importlib.util.spec_from_file_location("check_chrome_ua", HERE / "check-chrome-ua.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


def parse(v):
    if not VERSION.match(v):
        raise ValueError(f"not a Chrome version: {v!r}")
    return tuple(int(x) for x in v.split("."))


def pick(assets, stable_rows, soak_days, now):
    """(version, epoch it went Android stable) of the newest soaked build on the release, or None,
    and the newer builds on the release still soaking, as (version, days out)."""
    if isinstance(assets, dict):
        assets = assets.get("assets", [])
    on_release = {m.group(1) for a in assets if (m := ASSET.match(a.get("name", "")))}
    since = {}
    for r in stable_rows:
        v, t = r.get("version", ""), r.get("time")
        if VERSION.match(v) and isinstance(t, (int, float)):
            since[v] = min(since.get(v, t / 1000), t / 1000)
    known = sorted((v for v in on_release if v in since), key=parse, reverse=True)
    soaking = []
    for v in known:
        if now - since[v] >= soak_days * DAY:
            return (v, since[v]), soaking
        soaking.append((v, (now - since[v]) / DAY))
    return None, soaking


def subject(old, new, claim):
    om, nm = parse(old)[0], parse(new)[0]
    if nm == om:
        return f"Google requests now run on Chrome {nm}'s newest Cronet build, {new}, instead of {old}"
    same = ", the same Chrome Vela presents itself as," if nm == claim else ""
    return f"Google requests now run on the Cronet from Chrome {nm}{same} instead of {om}"


def bump(version, root):
    """Rewrites the pin when `version` is newer and returns the subject; None when it is not."""
    parse(version)
    props = root / "gradle.properties"
    with open(props, newline="") as f:
        text = f.read()
    found = PIN.findall(text)
    if len(found) != 1:
        raise ValueError(f"{props} has {len(found)} vela.cronetVersion lines, wanted 1")
    old = found[0].strip()
    if parse(version) <= parse(old):
        return None
    try:
        claim = _ua().claimed(root)[0]
    except (SystemExit, OSError, ValueError):
        claim = None
    with open(props, "w", newline="") as f:
        f.write(PIN.sub(f"vela.cronetVersion={version}", text, count=1))
    return subject(old, version, claim)


def check_aar(path, version, refs):
    """A list of problems with the AAR; empty when it checks out. Prints what was checked."""
    parse(version)
    errs = []
    data = Path(path).read_bytes()
    sha = hashlib.sha256(data).hexdigest()
    refs = [r.strip().lower().removeprefix("sha256:") for r in refs if r and r.strip()]
    if not refs:
        errs.append("no SHA-256 to check the file against")
    for r in refs:
        if r != sha:
            errs.append(f"SHA-256 is {sha}, the reference says {r}")
    if len(data) < MIN_AAR:
        errs.append(f"{len(data)} bytes, under {MIN_AAR}")
    try:
        z = zipfile.ZipFile(path)
    except zipfile.BadZipFile as e:
        return errs + [f"not a zip: {e}"]
    with z:
        bad = z.testzip()
        if bad:
            errs.append(f"{bad} fails its CRC")
        names = set(z.namelist())
        errs += [f"no {n}" for n in NEEDED if n not in names]
        for abi, (cls, machine) in ABIS.items():
            name = f"jni/{abi}/libcronet.{version}.so"
            if name not in names:
                errs.append(f"no {name}")
                continue
            head = z.open(name).read(20)
            size = z.getinfo(name).file_size
            if head[:4] != b"\x7fELF":
                errs.append(f"{name} is not ELF")
            elif head[4] != cls or head[5] != 1 or int.from_bytes(head[18:20], "little") != machine:
                errs.append(f"{name} is ELF class {head[4]}, machine {int.from_bytes(head[18:20], 'little')}, "
                            f"wanted class {cls}, machine {machine}")
            elif size < MIN_LIB:
                errs.append(f"{name} is {size} bytes, under {MIN_LIB}")
            else:
                print(f"- {abi}: libcronet.{version}.so, {size / 1e6:.1f} MB")
    if not errs:
        print(f"- SHA-256 {sha} matches {len(refs)} reference(s)")
    return errs


def main(argv=None):
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="cmd", required=True)
    p = sub.add_parser("pick")
    p.add_argument("--assets", required=True)
    p.add_argument("--stable", required=True)
    p.add_argument("--soak-days", type=float, required=True)
    p.add_argument("--now", type=float, default=None)
    c = sub.add_parser("check-aar")
    c.add_argument("aar")
    c.add_argument("version")
    c.add_argument("--sha256", action="append", default=[])
    b = sub.add_parser("bump")
    b.add_argument("version")
    b.add_argument("--root", default=str(HERE.parent))
    a = ap.parse_args(argv)
    if a.cmd == "pick":
        assets = json.loads(Path(a.assets).read_text())
        rows = json.loads(Path(a.stable).read_text())
        if not rows:
            print("chromiumdash listed no Android stable builds", file=sys.stderr)
            return 1
        now = time.time() if a.now is None else a.now
        got, soaking = pick(assets, rows, a.soak_days, now)
        for v, days in soaking:
            print(f"- {v} has been Android stable {days:.1f} days, under {a.soak_days:g}: not yet", file=sys.stderr)
        if got:
            day = time.strftime("%Y-%m-%d", time.gmtime(got[1]))
            print(f"- {got[0]} has been Android stable since {day}, {(now - got[1]) / DAY:.1f} days", file=sys.stderr)
            print(f"{got[0]} {day}")
        return 0
    if a.cmd == "check-aar":
        errs = check_aar(a.aar, a.version, a.sha256)
        for e in errs:
            print(f"cronet-{a.version}.aar: {e}", file=sys.stderr)
        return 1 if errs else 0
    s = bump(a.version, Path(a.root))
    if s:
        print(s)
    return 0


if __name__ == "__main__":
    sys.exit(main())
