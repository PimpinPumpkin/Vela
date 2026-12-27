"""The district tables of Russia, Kyrgyzstan and Honduras, each written in the layout AreaTables.parse reads.

usage: python tools/crimeworld/build_districts.py <ru|kg|hn> <input folder>     (writes into core's safety resources)
needs: shapely, numpy, rasterio, xlrd (kg)

Every input is a keyless public file, named in the function that reads it. In the input folder:
  wp_<ISO3>.tif       WorldPop Global2 R2025A, 2025, 1 km, constrained, UN adjusted (CC BY 4.0), from
                      https://data.worldpop.org/GIS/Population/Global_2015_2030/R2025A/2025/<ISO3>/v1/1km_ua/constrained/
  <ISO3>_ADM*.json    geoBoundaries gbOpen outlines, https://www.geoboundaries.org/api/current/gbOpen/<ISO3>/ADM*/
Residents are WorldPop's estimate over each outline, and the attribution says "estimated".
"""
import csv, gzip, html, json, os, re, sys, unicodedata
from pathlib import Path
from shapely.geometry import shape, mapping
from shapely.ops import unary_union
from shapely.strtree import STRtree

OUT = Path(__file__).resolve().parents[2] / "core/src/main/resources/app/vela/core/safety"

# The first two digits of a region's OKATO code (three for the two autonomous districts listed inside others) to ISO 3166-2.
OKATO = dict(p.split(":") for p in (
    "01:ALT 03:KDA 04:KYA 05:PRI 07:STA 08:KHA 10:AMU 11:ARK 12:AST 14:BEL 15:BRY 17:VLA 18:VGG 19:VLG 20:VOR 22:NIZ 24:IVA 25:IRK 26:IN "
    "27:KGD 28:TVE 29:KLU 30:KAM 32:KEM 33:KIR 34:KOS 36:SAM 37:KGN 38:KRS 40:SPE 41:LEN 42:LIP 44:MAG 45:MOW 46:MOS 47:MUR 49:NGR 50:NVS "
    "52:OMS 53:ORE 54:ORL 56:PNZ 57:PER 58:PSK 60:ROS 61:RYA 63:SAR 64:SAK 65:SVE 66:SMO 68:TAM 69:TOM 70:TUL 71:TYU 73:ULY 75:CHE 76:ZAB "
    "77:CHU 78:YAR 79:AD 80:BA 81:BU 82:DA 83:KB 84:AL 85:KL 86:KR 87:KO 88:ME 89:MO 90:SE 91:KC 92:TA 93:TY 94:UD 95:KK 96:CE 97:CU 98:SA "
    "99:YEV 111:NEN 711:KHM").split())
YAMALO = ("71140000", "YAN")


def load(p):
    return json.load(open(p, encoding="utf-8"))


def polys(g):
    g = g if g.is_valid else g.buffer(0)
    if g.geom_type == "GeometryCollection":
        g = unary_union([x for x in g.geoms if "olygon" in x.geom_type])
    return [g] if g.geom_type == "Polygon" else list(g.geoms)


def rings(g, tol, min_area=None, max_parts=12):
    """Outer rings, simplified with [tol] degrees, as flat [lat, lng, ...]; small parts dropped except the largest."""
    ps = sorted(polys(g), key=lambda p: -p.area)[:max_parts]
    if min_area is None:
        min_area = tol * tol * 12
    out = []
    for i, p in enumerate(ps):
        if i and p.area < min_area:
            continue
        t = tol
        while True:
            q = p.simplify(t)
            q = q if q.geom_type == "Polygon" else p
            pts = []
            for x, y in q.exterior.coords:
                a = (round(y, 3), round(x, 3))
                if not pts or pts[-1] != a:
                    pts.append(a)
            if len(pts) > 1 and pts[0] == pts[-1]:
                pts.pop()
            if len(pts) >= 4 or t < 1e-5:
                break
            t /= 3  # a unit smaller than the tolerance keeps its shape
        if len(pts) >= 3:
            out.append([c for a in pts for c in a])
    return out


def worldpop(tif, geoms):
    """Residents per geometry: the cells whose center each holds."""
    import numpy as np
    import rasterio
    from rasterio.features import rasterize
    with rasterio.open(tif) as r:
        a = r.read(1)
        a = np.where(a > 0, a, 0)
        lab = rasterize(((mapping(g), i + 1) for i, g in enumerate(geoms)), out_shape=a.shape, transform=r.transform, dtype="int32")
        s = np.bincount(lab.ravel(), weights=a.ravel(), minlength=len(geoms) + 1)
    print("   worldpop total", int(a.sum()), "in outlines", int(s[1:].sum()))
    return [int(x) for x in s[1:]]


def write(name, period, ref_name, units, geo, only, nat=None, dated=False):
    """[units] {key: [name, residents, violence, robbery, vehicle, person, theft(, all)]}. The reference row is the sum over
    the units; a kind counts there only when every unit has it. [nat] is the source's own national total per kind."""
    units = {k: v for k, v in units.items() if geo.get(k) and v[1] > 0}
    ref = [""] + [sum(u[1] for u in units.values())]
    for i in range(2, max(len(u) for u in units.values())):
        ref.append(None if any(len(u) <= i or u[i] is None for u in units.values()) else sum(u[i] for u in units.values()))
    d = {"period": period, "ref_name": ref_name, "ref": ref, "u": units, "geo": {k: geo[k] for k in units}, "only": only}
    if dated:
        d["dated"] = True
    if nat:
        d["nat"] = nat
    s = json.dumps(d, separators=(",", ":"), ensure_ascii=False)
    (OUT / name).write_text(s, encoding="utf-8", newline="\n")
    print(name, "units", len(units), "bytes", len(s), "gz", len(gzip.compress(s.encode())), "ref", ref, "national", nat)


def outlines(d, iso, level="ADM1", key="shapeName"):
    return {f["properties"][key]: (f["properties"]["shapeName"], shape(f["geometry"]).buffer(0)) for f in load(f"{d}/{iso}_{level}.json")["features"]}


def ru(d):
    """Russia by region, 2022, all registered crimes (totals only): the Prosecutor General's portal of legal statistics as
    republished by "Если быть точным" (tochno.st, CC BY 4.0), file data_crime_107_v20231202_wide.csv from data_crime_107_v20231202_csv.zip,
    https://tochno.st/datasets/crime, saved as ru_crime_wide.csv. Indicator Q112000001, "registered crimes, total". The data ends with 2022:
    the portal has been closed for updates since 2023, so the year stands in the row. The regions do not add up to the country (crimes
    of the transport police and the like belong to none). Crimea and Sevastopol are not in the outline file and not in the table."""
    values, country = {}, 0
    with open(f"{d}/ru_crime_wide.csv", encoding="utf-8-sig", newline="") as f:
        for r in csv.DictReader(f, delimiter=";"):
            if r["indicator_code"] != "Q112000001":
                continue
            if r["object_level"] == "страна":
                country = int(float(r["year2022"]))
            if r["object_level"] != "регион":
                continue
            code = r["object_okato"]
            if not code.strip("0"):  # the file gives Belgorod no codes
                code = {"\u0411\u0435\u043b\u0433\u043e\u0440\u043e\u0434\u0441\u043a\u0430\u044f \u043e\u0431\u043b\u0430\u0441\u0442\u044c": "14"}.get(r["object_name"], code)
            iso = YAMALO[1] if code == YAMALO[0] else OKATO.get(code[:3] if code[:3] in ("111", "711") else code[:2])
            if iso:
                values["RU-" + iso] = int(float(r["year2022"]))
    shapes = outlines(d, "RUS", key="shapeISO")
    print("   no outline:", sorted(set(values) - set(shapes)), "| no figure:", sorted(set(shapes) - set(values)))
    keys = [k for k in shapes if k in values]
    people = dict(zip(keys, worldpop(f"{d}/wp_RUS.tif", [shapes[k][1] for k in keys])))
    write("ru_regions.json", "2022", "the Russian rate", {k: [shapes[k][0], people[k], None, None, None, None, None, values[k]] for k in keys},
          {k: rings(shapes[k][1], 0.05) for k in keys}, "all crimes together", [None] * 5 + [country], dated=True)


def kg(d):
    """Kyrgyzstan by region, 2025, all registered crimes (totals only): National Statistical Committee table 5.06.00.08,
    https://www.stat.gov.kg/ru/statistics/download/dynamic/821/ (CC BY-NC-SA 4.0), saved as kg821.xls. The cities of Bishkek and Osh have
    no outline of their own in geoBoundaries ADM1, so each is read with the region around it."""
    import xlrd
    s = xlrd.open_workbook(f"{d}/kg821.xls").sheet_by_index(0)
    v = {str(s.cell_value(i, 2)).strip(): int(float(s.cell_value(i, s.ncols - 1))) for i in range(6, s.nrows)
         if s.cell_value(i, 2) and str(s.cell_value(i, s.ncols - 1)).strip()}
    rows = {"Batken Region": ("Batken Region", ["Batken oblast"]), "Jalal-Abad Region": ("Jalal-Abad Region", ["Jalal-Abat oblast"]),
            "Issyk-Kul Region": ("Issyk-Kul Region", ["Yssyk-Kul oblast"]), "Naryn Region": ("Naryn Region", ["Naryn oblast"]),
            "Osh Region": ("Osh Region with Osh city", ["Osh oblast", "Osh city"]), "Talas Region": ("Talas Region", ["Talas oblast"]),
            "Chuy Region": ("Chuy Region with Bishkek", ["Chui oblast", "Bishkek city"])}
    shapes = outlines(d, "KGZ")
    keys = [k for k in rows if k in shapes]
    people = dict(zip(keys, worldpop(f"{d}/wp_KGZ.tif", [shapes[k][1] for k in keys])))
    write("kg_regions.json", "2025", "the Kyrgyz rate",
          {k: [rows[k][0], people[k], None, None, None, None, None, sum(v[x] for x in rows[k][1])] for k in keys},
          {k: rings(shapes[k][1], 0.01) for k in keys}, "all crimes together", [None] * 5 + [v["Kyrgyz Republic"]])


def police_key(name):
    """A municipality as the app reads it from the police page: the letters a-z and digits only. An accented letter is dropped, not
    folded: the page is Latin-1 and the app's transport reads UTF-8, so both sides lose exactly those letters."""
    return re.sub(r"[^a-z0-9]", "", name.lower())


def hn(d):
    """Honduras by municipality: names, outlines and residents only. The National Police's figures are not stored: the app asks
    https://www.sepol.hn/sepol-estadisticas-incidencia-delito-municipio.php for them (HondurasPoliceSource). hn_police.html is one saved
    reply of that form (incact_cod=homicidios), read here for the police's own spelling of the municipalities. Outlines geoBoundaries
    ADM2 (CC BY 4.0), departments ADM1 (OSM, ODbL)."""
    import difflib
    text = open(f"{d}/hn_police.html", encoding="latin-1").read()
    police = []
    for r in re.findall(r"<tr.*?</tr>", text, re.S):
        c = [re.sub(r"\s+", " ", html.unescape(re.sub("<[^>]+>", "", x))).strip() for x in re.findall(r"<t[dh][^>]*>(.*?)</t[dh]>", r, re.S)]
        if len(c) == 3 and c[0].isdigit():
            m = re.match(r"(.*) \((.*)\)$", c[1])
            police.append((m.group(1), m.group(2)))

    def fold(s):
        s = "".join(c for c in unicodedata.normalize("NFD", s) if not unicodedata.combining(c))
        return re.sub(r"[^a-z0-9]", "", s.lower())

    departments = [(n, g) for n, g in outlines(d, "HND").values()]
    tree = STRtree([g for _, g in departments])
    shapes = {}
    for f in load(f"{d}/HND_ADM2.json")["features"]:
        g = shape(f["geometry"]).buffer(0)
        p = g.representative_point()
        i = next((j for j in tree.query(p) if departments[j][1].contains(p)), int(tree.nearest(p)))
        dep = fold(re.sub("(?i)departamento|department|de | dept", "", departments[i][0]))
        shapes[(dep, fold(f["properties"]["shapeName"]))] = g
    outline_departments = {k[0] for k in shapes}
    wanted = {fold(dep) for _, dep in police}
    by = {a: "bayislands" if a == "islasdelabahia" else (difflib.get_close_matches(a, outline_departments, 1, 0.5) or [a])[0] for a in wanted}
    rows, geo, missed = {}, {}, []
    for name, dep in police:
        here = [k[1] for k in shapes if k[0] == by[fold(dep)]]
        n = fold(name)
        m = n if n in here else (difflib.get_close_matches(n, here, 1, 0.75) or [None])[0]
        if m is None:
            missed.append((name, dep))
            continue
        key = police_key(dep) + "/" + police_key(name)
        assert key not in rows, key
        rows[key] = name.title()
        geo[key] = shapes[(by[fold(dep)], m)]
    print("   police rows", len(police), "not joined", missed)
    keys = list(rows)
    people = dict(zip(keys, worldpop(f"{d}/wp_HND.tif", [geo[k] for k in keys])))
    write("hn_municipalities.json", "", "the Honduran rate", {k: [rows[k], people[k], None, None, None, None, None] for k in keys},
          {k: rings(geo[k], 0.008) for k in keys}, "homicides only")


if __name__ == "__main__":
    {"ru": ru, "kg": kg, "hn": hn}[sys.argv[1]](sys.argv[2])
