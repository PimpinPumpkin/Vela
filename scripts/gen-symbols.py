#!/usr/bin/env python3
"""Generate app/src/main/java/app/vela/ui/icons/Sym.kt from Google's public icon repository (Apache 2.0,
github.com/google/material-design-icons).

Every icon name the app references as Sym.<Name> (with --rewrite also Icons.<Style>.<Name>), and every name Sym.kt already
holds, gets two ImageVectors: Sym.<Name> (filled) and SymOutlined.<Name> (not filled). The drawing is Material Symbols Outlined, weight
400, 24 px. The names in CLASSIC wear the older Material Icons drawing, which is fuller at the 16 to 20 dp of a place page's
rows and a trip's legs; Google Maps mixes the two sets the same way. Run after adding an icon to the app:
python3 scripts/gen-symbols.py [Name ...] [--rewrite] (a Name is added before anything uses it; --rewrite also swaps Icons.Default/Filled/Rounded/AutoMirrored.Filled -> Sym
and Icons.Outlined -> SymOutlined in the sources).
"""
import os, re, sys, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, "app/src/main/java")
OUT = os.path.join(SRC, "app/vela/ui/icons/Sym.kt")
PATTERN = re.compile(r"(?:androidx\.compose\.material\.icons\.)?Icons\.(Default|Filled|Outlined|Rounded|AutoMirrored\.(?:Filled|Outlined))\.([A-Za-z0-9]+)")
SYM_REF = re.compile(r"\bSym(?:Outlined)?\.([A-Z][A-Za-z0-9]+)")
SPECIAL = {"Clear": "close", "BookmarkBorder": "bookmark", "StarBorder": "star", "UTurnLeft": "u_turn_left", "ThreeSixty": "360",
           "DirectionsTransit": "directions_subway", "LocalGroceryStore": "shopping_cart", "Place": "location_on", "PushPin": "keep", "Terrain": "landscape"}
# name -> folder/name of the Material Icons drawing, for the filled and for the outlined set
CLASSIC = {
    "Sym": {
        "AddLocationAlt": "maps/add_location_alt", "ArrowBack": "navigation/arrow_back", "Call": "communication/phone", "DirectionsBike": "maps/directions_bike",
        "DirectionsBus": "maps/directions_bus", "DirectionsSubway": "maps/directions_subway", "DirectionsTransit": "maps/directions_transit",
        "DirectionsWalk": "maps/directions_walk", "EvStation": "maps/ev_station", "History": "action/history", "Hotel": "maps/hotel",
        "LocalDining": "maps/restaurant", "NavigateNext": "navigation/chevron_right", "Navigation": "maps/navigation", "Public": "social/public",
        "Refresh": "navigation/refresh", "Restaurant": "maps/restaurant", "Schedule": "action/schedule", "StarBorder": "toggle/star_outline",
        "Store": "action/store", "Train": "maps/train", "Tram": "maps/tram",
    },
    "SymOutlined": {
        "AddLocationAlt": "maps/add_location_alt", "ArrowBack": "navigation/arrow_back", "Attractions": "maps/attractions", "DirectionsBike": "maps/directions_bike",
        "DirectionsWalk": "maps/directions_walk", "Hotel": "maps/hotel", "LocalDining": "maps/restaurant", "NavigateNext": "navigation/chevron_right",
        "Place": "communication/location_on", "Refresh": "navigation/refresh", "Restaurant": "maps/restaurant", "StarBorder": "toggle/star_outline",
        "Storefront": "places/storefront",
    },
}
# The hollow share symbol looks off center in its box: moved 40 of 960 units left.
SHIFT_X = {("SymOutlined", "Share"): -40}
REPO = "https://raw.githubusercontent.com/google/material-design-icons/master/"
ALWAYS_OUTLINE = {"BookmarkBorder", "RadioButtonChecked", "RadioButtonUnchecked", "StarBorder"}

def snake(n):
    return SPECIAL.get(n) or re.sub(r"(?<=[a-z0-9])(?=[A-Z])", "_", n).lower()

def get(path):
    try:
        with urllib.request.urlopen(REPO + path, timeout=20) as r:
            return r.read().decode()
    except Exception:
        return None

def fetch(obj, name, fill):
    """The paths of one icon and the grid they are drawn on (960, or 24 for the classic drawings)."""
    classic = CLASSIC[obj].get(name)
    if classic:
        svg = get(f"src/{classic}/materialicons{'' if obj == 'Sym' else 'outlined'}/24px.svg")
        if not svg: return None, 24
        paths = [t for t in re.findall(r"<path [^>]*>", svg) if 'fill="none"' not in t]
        paths = [re.search(r' d="([^"]+)"', t).group(1) for t in paths]
        for cx, cy, r in re.findall(r'<circle cx="([\d.]+)" cy="([\d.]+)" r="([\d.]+)"', svg):
            d = float(r) * 2
            paths.append(f"M{float(cx) - float(r):g} {cy}a{r} {r} 0 1 0 {d:g} 0a{r} {r} 0 1 0 {-d:g} 0z")
        return paths, 24
    sym = snake(name)
    svg = get(f"symbols/web/{sym}/materialsymbolsoutlined/{sym}{'_fill1' if fill else ''}_24px.svg")
    if svg and 'viewBox="0 -960 960 960"' not in svg: svg = None  # an old file on another grid
    return (re.findall(r'<path d="([^"]+)"', svg) if svg else None), 960

files = []
names, mirrored = set(), set()
if os.path.exists(OUT):
    old = open(OUT, encoding="utf-8").read()
    for m in re.finditer(r'val (\w+): ImageVector by lazy \{ (?:symbol|classic)\("\w+", true', old): mirrored.add(m.group(1))
    names |= set(re.findall(r'val (\w+): ImageVector by lazy', old))  # an icon another change is about to use stays
for d, _, fs in os.walk(SRC):
    for f in fs:
        if f.endswith(".kt") and f != "Sym.kt":
            p = os.path.join(d, f); s = open(p, encoding="utf-8", newline="").read()
            found = PATTERN.findall(s)
            if found: files.append(p)
            for style, n in found if "--rewrite" in sys.argv else []:
                names.add(n)
                if style.startswith("AutoMirrored"): mirrored.add(n)
            # Icons already swapped over count too, or a rerun would drop them from Sym.kt.
            for n in SYM_REF.findall(s): names.add(n)

names |= {a for a in sys.argv[1:] if not a.startswith("--")}

lines = ["package app.vela.ui.icons", "",
         "// GENERATED by scripts/gen-symbols.py from Material Symbols Outlined and Material Icons (Apache License 2.0,",
         "// github.com/google/material-design-icons). Do not edit by hand; rerun the script.", "",
         "import androidx.compose.ui.graphics.Color", "import androidx.compose.ui.graphics.SolidColor",
         "import androidx.compose.ui.graphics.vector.ImageVector", "import androidx.compose.ui.graphics.vector.addPathNodes",
         "import androidx.compose.ui.unit.dp", ""]
missing = []
blocks = {"Sym": [], "SymOutlined": []}
for n in sorted(names):
    for obj, fill in (("Sym", n not in ALWAYS_OUTLINE), ("SymOutlined", False)):
        paths, grid = fetch(obj, n, fill)
        if not paths:
            missing.append(f"{n}->{snake(n)}"); break
        args = ", ".join('"' + p + '"' for p in paths)
        dx = SHIFT_X.get((obj, n))
        if dx: args += f", dx = {dx}f"
        blocks[obj].append(f'    val {n}: ImageVector by lazy {{ {"symbol" if grid == 960 else "classic"}("{n}", {"true" if n in mirrored else "false"}, {args}) }}')
for obj in ("Sym", "SymOutlined"):
    lines.append(f"object {obj} {{"); lines += blocks[obj]; lines.append("}"); lines.append("")
lines += ["private fun symbol(name: String, autoMirror: Boolean, vararg paths: String, dx: Float = 0f): ImageVector =",
          "    ImageVector.Builder(name = \"Sym.$name\", defaultWidth = 24.dp, defaultHeight = 24.dp,",
          "        viewportWidth = 960f, viewportHeight = 960f, autoMirror = autoMirror)",
          "        .addGroup(translationX = dx, translationY = 960f)",
          "        .apply { paths.forEach { addPath(pathData = addPathNodes(it), fill = SolidColor(Color.Black)) } }",
          "        .clearGroup()", "        .build()", "",
          "/** A Material Icons drawing: the 24 grid, y from the top. */",
          "private fun classic(name: String, autoMirror: Boolean, vararg paths: String): ImageVector =",
          "    ImageVector.Builder(name = \"Sym.$name\", defaultWidth = 24.dp, defaultHeight = 24.dp,",
          "        viewportWidth = 24f, viewportHeight = 24f, autoMirror = autoMirror)",
          "        .apply { paths.forEach { addPath(pathData = addPathNodes(it), fill = SolidColor(Color.Black)) } }",
          "        .build()", ""]
if missing: sys.exit(f"not written, could not load: {missing}")
os.makedirs(os.path.dirname(OUT), exist_ok=True)
open(OUT, "w").write("\n".join(lines))
print(f"{len(names)} icons, {len(files)} files; missing: {missing}")

if "--rewrite" in sys.argv:
    have = {n for n in names if not any(m.startswith(n + "->") for m in missing)}
    for p in files:
        s = open(p, encoding="utf-8", newline="").read()
        def sub(m):
            style, n = m.group(1), m.group(2)
            if n not in have: return m.group(0)
            return ("SymOutlined." if "Outlined" in style else "Sym.") + n
        s2 = PATTERN.sub(sub, s)
        if s2 == s: continue
        if "Icons." not in s2:
            s2 = re.sub(r"^import androidx\.compose\.material\.icons\..*\n", "", s2, flags=re.M)
        imports = [i for i in ("Sym", "SymOutlined") if re.search(rf"\b{i}\.", s2) and f"import app.vela.ui.icons.{i}\n" not in s2]
        if imports:
            s2 = re.sub(r"^(package [^\n]+\n)", lambda m: m.group(1) + "\n" + "".join(f"import app.vela.ui.icons.{i}\n" for i in imports), s2, count=1)
        open(p, "w", encoding="utf-8", newline="").write(s2)
    print("rewrote", len(files), "files")
