"""Build the places of the browse list from the camera list (README.md).

  python3 build_places.py     # app/src/main/assets/cameras/traffic_cameras.bin -> camera_places.bin beside it

Needs shapely and numpy. The outlines and the cities are downloaded once into cache/: Natural Earth's first-level regions at 1:50 million
(public domain) and GeoNames' cities of 15,000 people and more (CC BY 4.0), of which the ones of 50,000 and more are used.

A camera's country and region are the outline it stands in, or the nearest within about 5 km, else the country its row names. Its city is the
largest one within 30 km in the same country, else the nearest within 60 km. A city with fewer than 3 cameras folds into its region.
Run it after every build.py: a place names one of its cameras by its row.
"""
import collections, datetime, gzip, io, json, math, os, zipfile
import numpy as np
from shapely.geometry import shape, Point
from shapely import STRtree
from net import get

HERE = os.path.dirname(os.path.abspath(__file__))
ASSETS = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "cameras")
OUTLINES = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_50m_admin_1_states_provinces.geojson"
CITIES = "https://download.geonames.org/export/dump/cities15000.zip"
MIN_CITY = 3


def cached(name, url):
    path = os.path.join(HERE, "cache", name)
    if not os.path.exists(path):
        os.makedirs(os.path.dirname(path), exist_ok=True)
        status, _, body, _ = get(url, timeout=120)
        if status != 200:
            raise SystemExit(f"{url} answered {status}")
        with open(path, "wb") as f:
            f.write(body)
    return path


def cities_of():
    """(id, name, lat, lng, country, people) of every city of 50,000 and more."""
    with zipfile.ZipFile(cached("cities15000.zip", CITIES)) as z:
        rows = [l.split("\t") for l in z.read("cities15000.txt").decode("utf-8").split("\n") if l]
    # sections of a city (PPLX) are left out: the city itself has a row
    return [(r[0], r[1], r[4], r[5], r[8], r[14]) for r in rows if int(r[14] or 0) >= 50_000 and r[7] != "PPLX"]


def main():
    with open(os.path.join(ASSETS, "traffic_cameras.bin"), "rb") as f:
        rows = [l.split("\t", 7) for l in gzip.decompress(f.read()).decode("utf-8").split("\n")[1:] if l]
    n = len(rows)
    lat = np.array([float(r[0]) for r in rows]); lng = np.array([float(r[1]) for r in rows])
    live = np.array([r[2][:1] in ("h", "y") for r in rows]); hls = np.array([r[2][:1] == "h" for r in rows]); plain = np.array([("~" not in r[2]) for r in rows])
    # regions
    gj = json.load(open(cached("ne50_admin1.geojson", OUTLINES), encoding="utf-8"))
    geoms, meta = [], []
    for ft in gj["features"]:
        p = ft["properties"]; geoms.append(shape(ft["geometry"]))
        iso = (p.get("iso_a2") or "").strip(); code = p.get("iso_3166_2") or ""
        meta.append((iso if len(iso) == 2 and iso.isalpha() else code[:2], code, p.get("name") or code))
    tree = STRtree(geoms)
    pts = [Point(x, y) for x, y in zip(lng, lat)]
    hit = tree.query(pts, predicate="within")
    reg = {}
    for pi, gi in zip(hit[0], hit[1]): reg.setdefault(int(pi), int(gi))
    # nearest by distance for coastal misses (within ~0.05 deg)
    for i in range(n):
        if i not in reg:
            g = tree.nearest(pts[i])
            if g is not None and geoms[int(g)].distance(pts[i]) < 0.05: reg[i] = int(g)
    country = [meta[reg[i]][0] if i in reg else (rows[i][5] or "??") for i in range(n)]
    region = [meta[reg[i]][1] if i in reg else "" for i in range(n)]
    region_name = {m[1]: m[2] for m in meta}
    # cities
    cities = cities_of()
    clat = np.array([float(c[2]) for c in cities]); clng = np.array([float(c[3]) for c in cities])
    cpop = np.array([int(c[5]) for c in cities]); ccc = [c[4] for c in cities]
    cpts = [Point(x, y) for x, y in zip(clng, clat)]
    chit = tree.query(cpts, predicate="within"); creg = {}
    for pi, gi in zip(chit[0], chit[1]): creg.setdefault(int(pi), meta[int(gi)][1])
    ccc_arr = np.array(ccc); city_of = [-1] * n
    for i in range(n):
        dy = (clat - lat[i]) * 111.32; dx = (clng - lng[i]) * 111.32 * math.cos(math.radians(lat[i]))
        d = np.hypot(dx, dy)
        same = ccc_arr == country[i]
        near = np.where((d <= 30) & same)[0]            # inside a metro area: the biggest city wins (suburbs fold into it)
        if len(near): city_of[i] = int(near[np.argmax(cpop[near])]); continue
        far = np.where((d <= 60) & same)[0]
        if len(far): city_of[i] = int(far[np.argmin(d[far])])
    ccount = collections.Counter(city_of[i] for i in range(n) if city_of[i] >= 0)
    folded = {k for k, v in ccount.items() if v < MIN_CITY}
    for i in range(n):
        if city_of[i] in folded: city_of[i] = -1
    countries_with_regions = {meta[g][0] for g in set(reg.values())}
    # aggregate
    cb, rb, tb = collections.defaultdict(list), collections.defaultdict(list), collections.defaultdict(list)
    for i in range(n):
        cb[country[i]].append(i)
        if region[i]: rb[region[i]].append(i)
        if city_of[i] >= 0: tb[city_of[i]].append(i)
    names = dict(l.split(chr(9)) for l in open(os.path.join(HERE, "countries.tsv"), encoding="utf-8").read().split(chr(10)) if l)
    cname = lambda c: names.get(c, c)
    def zoom_center(idx):
        la = lat[idx]; ln = lng[idx]
        if len(idx) >= 20: l0, l1 = np.percentile(la, [3, 97]); o0, o1 = np.percentile(ln, [3, 97])
        else: l0, l1, o0, o1 = la.min(), la.max(), ln.min(), ln.max()
        clat_, clng_ = (l0 + l1) / 2, (o0 + o1) / 2
        lonspan = max(o1 - o0, 0.01) * 1.25; latspan = max(l1 - l0, 0.01) * 1.25
        z = min(math.log2(562 / lonspan), math.log2(562 * 1.6 * max(math.cos(math.radians(clat_)), 0.2) / latspan))
        return clat_, clng_, max(2.0, min(14.5, math.floor(z * 2) / 2))
    def rep(idx, clat_, clng_):
        cand = [i for i in idx if hls[i] and plain[i]] or [i for i in idx if hls[i]]
        if not cand: return -1
        return min(cand, key=lambda i: (lat[i] - clat_) ** 2 + (lng[i] - clng_) ** 2)
    def make(level, pid, parent, name, idx):
        c1, c2, z = zoom_center(idx); lv = int(sum(live[i] for i in idx))
        return (level, pid, parent, name.replace("\t", " "), c1, c2, z, lv, len(idx) - lv, rep(idx, c1, c2))
    out = []
    for cc, idx in sorted(cb.items(), key=lambda kv: -len(kv[1])):
        out.append(make("c", cc, "", cname(cc), idx))
        kids = []
        for code, ri in rb.items():
            if country[ri[0]] == cc: kids.append(make("r", code, cc, region_name[code], ri))
        cset = set(idx)
        for k, ti in tb.items():
            if country[ti[0]] != cc: continue
            parent = creg.get(k) if creg.get(k) in rb and country[rb[creg[k]][0]] == cc else cc
            kids.append(make("t", f"g{cities[k][0]}", parent, cities[k][1], ti))
        kids.sort(key=lambda r: (-(r[7] + r[8]), r[3]))
        out += kids
    today = datetime.date.today().strftime("%Y%m%d")
    lines = [f"#vela-camindex\t1\t{len(out)}\t{today}"]
    for r in out:
        lines.append("\t".join([r[0], r[1], r[2], r[3], f"{r[4]:.3f}", f"{r[5]:.3f}", f"{r[6]:g}", str(r[7]), str(r[8]), str(r[9])]))
    blob = gzip.compress(("\n".join(lines) + "\n").encode("utf-8"), 9, mtime=0)
    with open(os.path.join(ASSETS, "camera_places.bin"), "wb") as f:
        f.write(blob)
    print("places", len(out), "countries", len(cb), "regions", len(rb), "cities", len(tb), "index bytes", len(blob))


if __name__ == "__main__":
    main()
