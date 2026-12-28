#!/usr/bin/env python3
"""Cut the app's four interface font files out of the open Google Sans.

Google Sans is published under the SIL Open Font License 1.1 at
https://github.com/google/fonts/tree/main/ofl/googlesans as one variable font (weight 400 to 700,
optical size 17 to 18, 5 MB). The app needs two weights at the two optical sizes, for Latin, Greek
and Cyrillic only. This script downloads the font at a pinned commit, checks its hash, drops the
other scripts, and writes four static files (about 190 KB each) and the license:

  app/src/main/res/font/google_sans_text_regular.ttf   optical size 17, weight 400: body text
  app/src/main/res/font/google_sans_text_medium.ttf    optical size 17, weight 500
  app/src/main/res/font/google_sans_regular.ttf        optical size 18, weight 400: titles
  app/src/main/res/font/google_sans_medium.ttf         optical size 18, weight 500
  app/src/main/assets/licenses/GoogleSans-OFL.txt
  app/src/main/assets/licenses/GoogleSans-TRADEMARKS.txt

Nothing is drawn or moved by hand: the outlines, widths and kerning are the font's own.
Usage: pip install fonttools; python3 scripts/build-ui-fonts.py [workdir]
"""
import hashlib
import sys
import tempfile
import urllib.request
from pathlib import Path

from fontTools import subset
from fontTools.ttLib import TTFont
from fontTools.varLib import instancer

COMMIT = "d4eb04601981780781306966afb88e876652bab4"
BASE = f"https://raw.githubusercontent.com/google/fonts/{COMMIT}/ofl/googlesans/"
SOURCES = {
    "GoogleSans%5BGRAD%2Copsz%2Cwght%5D.ttf": "d0a87d835a944b8b40d0e82a5651bb59ab97b936a2aeed5946eb57e7b2a3a90a",
    "OFL.txt": "2b75ef20f13d83a7514aee452c4782c20cdc9ff2dee17600f44d37a06d4fb958",
    "TRADEMARKS.md": "215bc8c1ce46d1b81531f33ebb5af201e7a5da76b8f3ae4c705336fd70fc89e1",
}
# Latin with its extensions (Vietnamese too), Greek, Cyrillic, punctuation, currency, number forms,
# arrows, math, shapes. Other scripts keep the phone's own fonts, letter by letter.
RANGES = [
    (0x0020, 0x024F), (0x0250, 0x02FF), (0x0300, 0x036F), (0x0370, 0x03FF), (0x0400, 0x052F),
    (0x1E00, 0x1EFF), (0x1F00, 0x1FFF), (0x2000, 0x206F), (0x2070, 0x209F), (0x20A0, 0x20CF),
    (0x2100, 0x214F), (0x2150, 0x218F), (0x2190, 0x21FF), (0x2200, 0x22FF), (0x25A0, 0x25FF),
    (0x2700, 0x27BF), (0xFFFD, 0xFFFD),
]
FEATURES = ["ccmp", "locl", "rlig", "liga", "clig", "calt", "rclt", "kern", "mark", "mkmk",
            "tnum", "pnum", "lnum", "frac", "numr", "dnom", "case", "ordn", "sups", "subs"]
CUTS = [("google_sans_text_regular", 17, 400), ("google_sans_text_medium", 17, 500),
        ("google_sans_regular", 18, 400), ("google_sans_medium", 18, 500)]


def fetch(work: Path) -> dict:
    out = {}
    for name, want in SOURCES.items():
        path = work / name.replace("%5B", "-").replace("%2C", "-").replace("%5D", "")
        if not path.is_file():
            path.write_bytes(urllib.request.urlopen(BASE + name).read())
        got = hashlib.sha256(path.read_bytes()).hexdigest()
        if got != want:
            sys.exit(f"{name}: sha256 {got}, expected {want}")
        out[name] = path
    return out


def cut_subset(source: Path, target: Path) -> None:
    options = subset.Options()
    options.layout_features = FEATURES
    options.name_IDs = ["*"]  # the copyright, trademark and license lines stay in the file
    options.notdef_outline = True
    options.recalc_timestamp = False
    options.drop_tables += ["BASE"]
    font = subset.load_font(str(source), options)
    cutter = subset.Subsetter(options)
    cutter.populate(unicodes=[c for a, b in RANGES for c in range(a, b + 1)])
    cutter.subset(font)
    font.save(target)


def main() -> None:
    work = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(tempfile.gettempdir()) / "vela-ui-fonts"
    work.mkdir(parents=True, exist_ok=True)
    root = Path(__file__).resolve().parent.parent
    files = fetch(work)
    small = work / "subset.ttf"
    cut_subset(files[next(iter(SOURCES))], small)
    for name, size, weight in CUTS:
        font = TTFont(small, recalcTimestamp=False)
        font = instancer.instantiateVariableFont(font, {"opsz": size, "wght": weight, "GRAD": 0})
        out = root / "app/src/main/res/font" / f"{name}.ttf"
        font.save(out)
        print(f"{out.name}: {len(font.getBestCmap())} characters, {out.stat().st_size} bytes")
    licenses = root / "app/src/main/assets/licenses"
    for name, target in (("OFL.txt", "GoogleSans-OFL.txt"), ("TRADEMARKS.md", "GoogleSans-TRADEMARKS.txt")):
        text = files[name].read_text("utf8").replace("\r\n", "\n").rstrip("\n") + "\n"
        (licenses / target).write_text(text, "utf8", newline="\n")


if __name__ == "__main__":
    main()
