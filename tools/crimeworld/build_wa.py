"""Western Australia, police district table with outlines: au_wa_districts.json.

Inputs (folder): wa_ts2.xlsx = WA Police Force "crime time series data" (https://www.wa.gov.au/media/48429/download; personal use under the site's terms), one sheet per district, monthly
rows from row 9 with header row 8; wa_districts.geojson = "WA Police Force District Boundaries (WAPOL-002)" shapefile converted with shp2geojson.py; abs_sa2_wa.geojson = ABS ASGS 2021 SA2 outlines of Western Australia
(geo.abs.gov.au ASGS2021/SA2, generalized) and au_abs_erp_sa2_2024.csv = ABS estimated resident population by SA2 (2024). A district's residents are the ERP of the SA2s whose centroid lies in its outline.
Newest 12 months of the series. Violence = homicide + recent sexual offenses + assault (family and non-family); robbery = robbery total; vehicle = stealing of a motor vehicle + stealing from a motor vehicle;
general theft = stealing total + stealing of a motor vehicle.
usage: build_wa.py folder out.json
"""
import csv, json, sys, gzip, warnings, collections
import openpyxl
from shapely.geometry import shape, Point
warnings.simplefilter("ignore")
F = sys.argv[1]
wb = openpyxl.load_workbook(f"{F}/wa_ts2.xlsx", read_only=True)
feats = json.load(open(f"{F}/wa_districts.geojson", encoding="utf-8"))["features"]
erp = {}
for r in csv.DictReader(open(f"{F}/au_abs_erp_sa2_2024.csv", encoding="utf-8")):
    erp[r["ASGS_2021"]] = int(float(r["OBS_VALUE"]))
sa2 = [(f["properties"]["sa2_code_2021"], shape(f["geometry"]).centroid) for f in json.load(open(f"{F}/abs_sa2_wa.geojson", encoding="utf-8"))["features"] if f.get("geometry")]
geoms = [(f["properties"]["MAP_LABEL"].title(), shape(f["geometry"]).buffer(0)) for f in feats]
dpop = collections.Counter()
for code, c in sa2:
    if code not in erp: continue
    hit = next((n for n, g in geoms if g.contains(c)), None) or min(geoms, key=lambda ng: ng[1].distance(c))[0]
    dpop[hit] += erp[code]
def rnd(r):
    pts = []
    for x, y in r:
        p = (round(y, 2), round(x, 2))
        if not pts or pts[-1] != p: pts.append(p)
    if len(pts) > 1 and pts[0] == pts[-1]: pts.pop()
    return pts
u = {}; geo = {}; tot = [0, 0, 0, 0]; totp = 0; period = None
for name, g in geoms:
    sheet = next((s for s in wb.sheetnames if s.upper().startswith(name.upper()) and "District" in s), None)
    if not sheet: print("no sheet for", name); continue
    rows = [r for r in wb[sheet].iter_rows(values_only=True)]
    hdr = rows[7]; col = lambda t, nth=0: [i for i, h in enumerate(hdr) if h and str(h).strip().startswith(t)][nth]
    data = [r for r in rows[8:] if r[0] is not None and hasattr(r[0], "year")][-12:]
    period = "12 months to %s %d" % (data[-1][0].strftime("%b"), data[-1][0].year)
    S = lambda i: sum(int(r[i] or 0) for r in data)
    v = S(col("Homicide Total")) + S(col("Recent Sexual Offence")) + S(col("Assault (Family) Total")) + S(col("Assault (Non-Family) Total"))
    rob = S(col("Robbery Total")); mv = S(col("Stealing of Motor Vehicle")); fmv = S(col("Stealing From Motor Vehicle")); st = S(col("Stealing Total"))
    p = dpop[name]
    u[name.lower().replace(" ", "-")] = [name + " District", p, v, rob, mv + fmv, None, st + mv]
    totp += p
    for i, x in enumerate((v, rob, mv + fmv, st + mv)): tot[i] += x
    q = g.simplify(0.01); parts = [q] if q.geom_type == "Polygon" else list(q.geoms)
    geo[name.lower().replace(" ", "-")] = [[c for pt in rnd(list(z.exterior.coords)) for c in pt] for z in sorted(parts, key=lambda z: -z.area)[:4] if len(z.exterior.coords) > 3]
print("districts", len(u), "residents", totp, period)
out = {"period": period, "ref_name": "the Western Australian rate", "ref": ["", totp, tot[0], tot[1], tot[2], None, tot[3]], "u": u, "geo": geo}
s = json.dumps(out, separators=(",", ":"), ensure_ascii=False)
open(sys.argv[2], "w", encoding="utf-8", newline="\n").write(s); print(len(s), len(gzip.compress(s.encode())))
