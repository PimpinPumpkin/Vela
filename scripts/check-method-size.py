#!/usr/bin/env python3
"""scripts/check-method-size.py app.apk... [--limit 10000]

Fails when a method of the app is over the size ART compiles. Its optimizing compiler skips every
method of more than 10,000 code units (HGraphBuilder::SkipCompilation, kDefaultHugeMethodThreshold),
at install time and in the JIT, so such a method stays interpreted and no baseline profile helps it.

Give it a RELEASE APK: R8's inlining decides the size. Class and method names are shortened there, so
each hit is printed with the first strings its code uses. Search the sources for those, move a part of
the method into a function of its own and mark that `@DoNotInline`, or R8 puts it straight back
(SPEC 15, Method size).
"""
import re
import struct
import sys
import zipfile

LIMIT = 10_000
CLOSE = 0.85  # methods over this share of the limit are listed, and fail nothing
LIBRARIES = ("net/osmand/", "org/", "com/", "kotlin", "androidx/", "android/", "okhttp3/", "coil", "io/", "j$/")
# Methods that may stay over the limit: a string only that method uses, and the reason.
ALLOWED = {}
# Code units per instruction, by opcode.
W = [1,1,2,3,1,2,3,1,2,3] + [1]*9 + [2,3,2,2,3,5,2,2,3,2,1,1,2,2,1,2,2,3,3,3,1,1,2,3,3,3] + [2]*17 + [1]*6 + [2]*42 + [3]*5 + [1] + [3]*5 + [1]*2 \
    + [1]*21 + [2]*32 + [1]*32 + [2]*19 + [1]*23 + [4]*2 + [3]*2 + [2]*2
assert len(W) == 256


def uleb(b, o):
    r = s = 0
    while True:
        x = b[o]; o += 1; r |= (x & 127) << s; s += 7
        if x < 128: return r, o


def big_methods(b, limit):
    """(size, registers, class.method, strings) of every method over `limit` code units in one dex file."""
    so, to, mo, cn, co = (struct.unpack_from("<I", b, o)[0] for o in (60, 68, 92, 96, 100))
    def string(i):
        o = struct.unpack_from("<I", b, so + 4 * i)[0]; _, o = uleb(b, o)
        return b[o:b.index(b"\0", o)].decode("utf-8", "replace")
    def strings(at, size):
        got, o, end = [], at, at + 2 * size
        while o < end:
            op, hi = b[o], b[o + 1]
            if op == 0 and hi:  # a switch or array payload, not code
                n = struct.unpack_from("<H", b, o + 2)[0]
                o += 2 * (4 + n * 2 if hi == 1 else 2 + n * 4 if hi == 2 else 4 + (struct.unpack_from("<I", b, o + 4)[0] * n + 1) // 2)
                continue
            if op in (0x1A, 0x1B):
                s = string(struct.unpack_from("<H" if op == 0x1A else "<I", b, o + 2)[0])
                if len(s) > 3 and "coroutine" not in s: got.append(s)
            o += 2 * W[op]
        return got
    for c in range(cn):
        d = struct.unpack_from("<I", b, co + 32 * c + 24)[0]
        if not d: continue
        counts, o = [], d
        for _ in range(4): x, o = uleb(b, o); counts.append(x)
        for _ in range(counts[0] + counts[1]): _, o = uleb(b, o); _, o = uleb(b, o)
        for n in counts[2:]:
            m = 0
            for _ in range(n):
                x, o = uleb(b, o); m += x; _, o = uleb(b, o); code, o = uleb(b, o)
                size = struct.unpack_from("<I", b, code + 12)[0] if code else 0
                if size > limit:
                    cls, _, name = struct.unpack_from("<HHI", b, mo + 8 * m)
                    cls = string(struct.unpack_from("<I", b, to + 4 * cls)[0])[1:-1]
                    yield size, struct.unpack_from("<H", b, code)[0], cls + "." + string(name), strings(code + 16, size)


def main(argv):
    limit = LIMIT
    if "--limit" in argv:
        at = argv.index("--limit")
        limit = int(argv[at + 1])
        argv = argv[:at] + argv[at + 2:]
    if len(argv) < 2:
        sys.exit(__doc__)
    bad = 0
    for apk in argv[1:]:
        with zipfile.ZipFile(apk) as z:
            dexes = [z.read(n) for n in z.namelist() if re.fullmatch(r"classes\d*\.dex", n)]
        found = sorted((m for d in dexes for m in big_methods(d, int(limit * CLOSE))), reverse=True)
        print(f"{apk}: methods over {int(limit * CLOSE)} code units (the limit is {limit})")
        for size, regs, name, used in found:
            if name.startswith(LIBRARIES) or name.endswith("<clinit>"):  # not ours to cut, or run once
                continue
            why = next((w for s, w in ALLOWED.items() if s in used), None)
            over = size > limit and why is None
            bad += over
            print(f"  {'TOO LARGE' if over else 'allowed' if size > limit else 'close'}: {size} units, {regs} registers, {name}: {why or ascii(used[:6])}")
    if bad:
        print(f"::error::{bad} method(s) over {limit} code units: ART's optimizing compiler skips them, so they stay interpreted. See scripts/check-method-size.py.")
    return 1 if bad else 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
