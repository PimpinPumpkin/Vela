#!/usr/bin/env python3
"""Build the map letters that ship inside the app (app/src/main/assets/glyphs).

The map draws its names from signed distance field ranges (24 px, 3 px border, radius 8, cutoff 0.25),
the format MapLibre reads. Two sets are drawn here from open fonts and answered from the app before
the font host is asked (offline/GlyphFallback):

  Noto Sans Medium    Google Sans Medium: streets up close, larger cities, regions, neighborhoods
  Noto Sans Regular   Roboto Regular: small towns, parks, water, places, streets far out

Both cover Latin with its extensions and Vietnamese, Greek, Cyrillic and punctuation. A character the
font lacks keeps the letter Vela's font host serves in "Noto Sans Regular" (Google Sans Flex over
Roboto over Noto, made by scripts/build-map-fonts.sh). "Noto Sans Bold" and "Noto Sans Italic" are
copies of the Latin ranges of that host, for a map that cannot reach it. The stack names are the ones
the basemap style asks for.

Every source is open: Google Sans, Google Sans Flex, Roboto and Noto Sans are under the SIL Open Font
License 1.1, and their licenses are written to app/src/main/assets/licenses. Fonts come from google/fonts at a pinned
commit, checked by hash.

Usage: pip install fonttools pillow numpy opencv-python-headless
       python3 scripts/build-map-letters.py [workdir]
"""
import hashlib
import sys
import tempfile
import urllib.parse
import urllib.request
from pathlib import Path

import cv2
import numpy as np
from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
GLYPHS = ROOT / "app/src/main/assets/glyphs"
LICENSES = ROOT / "app/src/main/assets/licenses"
FONTS = "https://raw.githubusercontent.com/google/fonts/"
SANS_AT = "d4eb04601981780781306966afb88e876652bab4/ofl/googlesans/"
ROBOTO_AT = "1c627bfa375fc51cf86fabeca4f6e08a95f0aa5c/ofl/roboto/"
NOTO_AT = "c92b209a838649c205a1565b5f28c1973e049659/ofl/notosans/"
FILES = {  # name in the work folder: (address, sha256)
    "GoogleSans.ttf": (SANS_AT + "GoogleSans[GRAD,opsz,wght].ttf", "d0a87d835a944b8b40d0e82a5651bb59ab97b936a2aeed5946eb57e7b2a3a90a"),
    "Roboto.ttf": (ROBOTO_AT + "Roboto[wdth,wght].ttf", "d7598e12c5dbef095ff8272cfc55da0250bd07fbdecbac8a530b9b277872a134"),
    "GoogleSans-OFL.txt": (SANS_AT + "OFL.txt", "2b75ef20f13d83a7514aee452c4782c20cdc9ff2dee17600f44d37a06d4fb958"),
    "GoogleSans-TRADEMARKS.txt": (SANS_AT + "TRADEMARKS.md", "215bc8c1ce46d1b81531f33ebb5af201e7a5da76b8f3ae4c705336fd70fc89e1"),
    "Roboto-OFL.txt": (ROBOTO_AT + "OFL.txt", "061402327a96aadb0bfb694a960ed289ecd38d383e396243831ab81feb109c41"),
    "NotoSans-OFL.txt": (NOTO_AT + "OFL.txt", "cee9892f9f0cc8fe882c9e9537ee6a89621d86ee7ceaf70b02e2b2b1c25c061a"),
}
HOST = "https://pimpinpumpkin.github.io/Vela/fonts/"
DRAWN = ["0-255", "256-511", "768-1023", "1024-1279", "7680-7935", "8192-8447"]
COPIED = ["0-255", "256-511", "7680-7935", "8192-8447"]

SIZE = 24
BORDER = 3
RADIUS = 8
CUTOFF = 0.25
OVER = 16  # pixels per field pixel when a letter is drawn for measuring
BASELINE = 24  # what the shipped sets subtract from a letter's top
# Each side of a stem is drawn this much heavier, in px at 24 px. A letter thinner than its halo washes
# out on the dark map; this is a third of a pixel per stem at the size a street name has.
HEAVIER = 0.09
# MapLibre sets letters by whole pixels at 24 px and has no kerning. Google Sans is spaced with kerning
# in mind: without it "o" rounds down and a long name closes up, and "1" stands in a gap of its own.
# In thousandths of the letter size.
SANS_SPACING = {"": 2, "1": -36}


def download(work: Path) -> None:
    for name, (path, want) in FILES.items():
        out = work / name
        if not out.is_file():
            out.write_bytes(urllib.request.urlopen(FONTS + urllib.parse.quote(path)).read())
        got = hashlib.sha256(out.read_bytes()).hexdigest()
        if got != want:
            sys.exit(f"{name}: sha256 {got}, expected {want}")


def host_range(work: Path, stack: str, span: str) -> bytes:
    out = work / stack / f"{span}.pbf"
    if not out.is_file():
        out.parent.mkdir(parents=True, exist_ok=True)
        request = urllib.request.Request(f"{HOST}{urllib.parse.quote(stack)}/{span}.pbf", headers={"User-Agent": "Vela-build"})
        out.write_bytes(urllib.request.urlopen(request).read())
    return out.read_bytes()


def static_font(source: Path, target: Path, axes: dict) -> None:
    options = subset.Options()
    options.layout_features = []
    options.name_IDs = ["*"]
    font = subset.load_font(str(source), options)
    cutter = subset.Subsetter(options)
    cutter.populate(unicodes=[c for span in DRAWN for c in range(int(span.split("-")[0]), int(span.split("-")[1]) + 1)])
    cutter.subset(font)
    instancer.instantiateVariableFont(font, axes).save(target)


def draw(ttf: Path, chars, spacing: dict) -> dict:
    """The letters of [ttf] as {code: field} with the message fields MapLibre's glyph format has."""
    font = TTFont(ttf)
    names, widths, em = font.getBestCmap(), font["hmtx"], font["head"].unitsPerEm
    face = ImageFont.truetype(str(ttf), SIZE * OVER, layout_engine=ImageFont.Layout.BASIC)
    height, left, base = 72 * OVER, 32 * OVER, 46 * OVER
    out = {}
    for code in chars:
        if code not in names:
            continue
        extra = spacing.get(chr(code), spacing.get("", 0)) if widths[names[code]][0] else 0
        advance = int(round((widths[names[code]][0] + extra * em / 1000) * SIZE / em))
        image = Image.new("L", (max(height, (advance + 48) * OVER), height))
        ImageDraw.Draw(image).text((left, base), chr(code), font=face, fill=255, anchor="ls")
        ink = np.asarray(image) > 127
        rows, cols = np.where(ink)
        if not len(cols):
            out[code] = dict(bitmap=b"", width=0, height=0, left=0, top=0, advance=advance)
            continue
        x0 = int(np.floor((cols.min() - left) / OVER))
        x1 = int(np.ceil((cols.max() + 1 - left) / OVER))
        y0 = int(np.floor((rows.min() - base) / OVER))
        y1 = int(np.ceil((rows.max() + 1 - base) / OVER))
        mask = ink.astype(np.uint8)
        distance = (cv2.distanceTransform(1 - mask, cv2.DIST_L2, 5) - cv2.distanceTransform(mask, cv2.DIST_L2, 5)) / OVER
        field = distance[
            base + (y0 - BORDER) * OVER + OVER // 2:base + (y1 + BORDER) * OVER:OVER,
            left + (x0 - BORDER) * OVER + OVER // 2:left + (x1 + BORDER) * OVER:OVER,
        ]
        values = np.clip(np.round(255 * (1 - CUTOFF - (field - HEAVIER) / RADIUS)), 0, 255).astype(np.uint8)
        out[code] = dict(bitmap=values.tobytes(), width=x1 - x0, height=y1 - y0, left=x0, top=-y0 - BASELINE, advance=advance)
    return out


def varint(n: int) -> bytes:
    out = bytearray()
    while n > 127:
        out.append(n & 127 | 128)
        n >>= 7
    return bytes(out + bytes([n]))


def message(field: int, body: bytes) -> bytes:
    return varint(field << 3 | 2) + varint(len(body)) + body


def encode(code: int, g: dict) -> bytes:
    zigzag = lambda n: varint((n << 1) ^ (n >> 31))
    body = b"\x08" + varint(code) + (message(2, g["bitmap"]) if g["bitmap"] else b"")
    body += b"\x18" + varint(g["width"]) + b"\x20" + varint(g["height"])
    return body + b"\x28" + zigzag(g["left"]) + b"\x30" + zigzag(g["top"]) + b"\x38" + varint(g["advance"])


def fields(data: bytes):
    i = 0

    def number():
        nonlocal i
        value = shift = 0
        while True:
            byte = data[i]
            i += 1
            value |= (byte & 127) << shift
            shift += 7
            if byte < 128:
                return value

    while i < len(data):
        key = number()
        if key & 7 == 0:
            yield key >> 3, number()
        else:
            size = number()
            yield key >> 3, data[i:i + size]
            i += size


def letters_of(data: bytes) -> dict:
    """{code: the letter's own bytes} of a glyph range."""
    out = {}
    for _, stack in fields(data):
        for field, body in fields(stack):
            if field == 3:
                out[next(v for f, v in fields(body) if f == 1)] = body
    return out


def main() -> None:
    work = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(tempfile.gettempdir()) / "vela-map-letters"
    work.mkdir(parents=True, exist_ok=True)
    download(work)
    static_font(work / "GoogleSans.ttf", work / "sans-medium.ttf", {"opsz": 18, "wght": 500, "GRAD": 0})
    static_font(work / "Roboto.ttf", work / "roboto-regular.ttf", {"wdth": 100, "wght": 400})
    for stack, ttf, spacing in (("Noto Sans Medium", "sans-medium.ttf", SANS_SPACING), ("Noto Sans Regular", "roboto-regular.ttf", {})):
        (GLYPHS / stack).mkdir(parents=True, exist_ok=True)
        for span in DRAWN:
            first, last = map(int, span.split("-"))
            letters = letters_of(host_range(work, "Noto Sans Regular", span))
            drawn = {c: encode(c, g) for c, g in draw(work / ttf, range(max(first, 32), last + 1), spacing).items()}
            letters.update(drawn)
            body = message(1, stack.encode()) + message(2, span.encode()) + b"".join(message(3, letters[c]) for c in sorted(letters))
            (GLYPHS / stack / f"{span}.pbf").write_bytes(message(1, body))
            print(f"{stack} {span}: {len(drawn)} drawn, {len(letters) - len(drawn)} from the host")
    for stack in ("Noto Sans Bold", "Noto Sans Italic"):
        (GLYPHS / stack).mkdir(parents=True, exist_ok=True)
        for span in COPIED:
            (GLYPHS / stack / f"{span}.pbf").write_bytes(host_range(work, stack, span))
    for name in FILES:
        if name.endswith(".txt"):
            text = (work / name).read_text("utf8").replace("\r\n", "\n").rstrip("\n") + "\n"
            (LICENSES / name).write_text(text, "utf8", newline="\n")


if __name__ == "__main__":
    main()
