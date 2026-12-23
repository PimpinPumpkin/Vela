"""Build the app's traffic camera list from the operators' own lists (README.md).

  python3 build.py                      # the list that ships + extra/*.tsv -> out/traffic_cameras.bin and out/region-hosts.tsv
  python3 build.py --fresh              # extra/ alone, without the list that ships
  python3 build.py --replace a,b        # the sources a and b from extra/ alone, so cameras their operators took off are gone
  python3 build.py --without a,b        # without these sources (verify.py names the dead ones)

A row stays when its kind is one the app can show, its country is in countries_in.txt and it stands in one of them, and no earlier row has
its address. Then the places:
- A camera of another source within 30 m with a similar name, or within 8 m and of the same kind, is the same camera, unless both names state
  a direction and the two differ (North and South, "WB", "S-E"). The earlier row stays.
- A stream or a clip takes the place of a still picture of the same camera, but for one that plays only in its own country (`~geo`).
- Two addresses of one source are two views of one pole and both stay, but a source that now has a stream or a clip where the list that ships
  has its still picture shows the same camera better.
host-rules.csv changes or drops the rows of single servers, each with what was seen there.
"""
import argparse, collections, csv, datetime, glob, gzip, json, math, os, re

from net import get

HERE = os.path.dirname(os.path.abspath(__file__))
SHIPPED = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "cameras", "traffic_cameras.bin")
LETTERS = "shp"
WAYS = ("", "mp4", "mjpeg", "b64json", "jsonpick", "jsonurl")
CATEGORIES = ("", "city_street", "beach_nature", "airport", "rail", "other")
STILLS = ("s", "s~b64json", "s~jsonpick")  # the kinds that show a picture: moving pictures of the same camera take their row
# lists made by others, read after the operators' own
OTHERS = ("les", "it_southtyrol", "alltrafficcams_borders", "worldwatcher", "osm_webcams", "odh_webcams")
BORDERS = "https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_50m_admin_0_countries.geojson"
DIRECTIONS = {"north": "n", "south": "s", "east": "e", "west": "w", "northbound": "n", "southbound": "s", "eastbound": "e", "westbound": "w",
              "northeast": "ne", "northwest": "nw", "southeast": "se", "southwest": "sw", "nb": "n", "sb": "s", "eb": "e", "wb": "w",
              "ne": "ne", "nw": "nw", "se": "se", "sw": "sw", "n": "n", "s": "s", "e": "e", "w": "w"}
# addresses inside somebody's own network
PRIVATE = re.compile(r"(10|127|192\.168|172\.(1[6-9]|2\d|3[01]))\.[\d.]+$")

Row = collections.namedtuple("Row", "lat lng kind refresh source country name url")


def moving(kind):
    """Streams, clips the operator renews and MJPEG: what the app counts as live or moving."""
    return kind[0] in "hy" or kind.startswith(("s~mp4", "s~mjpeg"))


def read_list(path):
    with open(path, "rb") as f:
        head, *lines = gzip.decompress(f.read()).decode("utf-8").rstrip("\n").split("\n")
    return head.split("\t"), [Row(*l.split("\t")) for l in lines]


def words(name):
    return {w for w in re.split(r"[^0-9a-z]+", name.lower()) if len(w) > 1}


def headings(name):
    """The directions a name states, as letters. In "1700 N" the letter is a street address."""
    out, before = set(), ""
    for w in re.split(r"[^a-z0-9]+", name.lower()):
        if not (len(w) == 1 and before.isdigit()):
            out.update(DIRECTIONS.get(w, ""))
        before = w
    return out


def host(url):
    return re.sub(r"^https?://([^/:?#]+).*", r"\1", url, flags=re.S).lower()


def host_rules():
    """host-rules.csv: `host,action,seen`. drop = no row of the server; mjpeg = its plain stills are streams; https = it serves the same over
    https; region=XX = it answers only inside that country (region-hosts.tsv in the app)."""
    with open(os.path.join(HERE, "host-rules.csv"), encoding="utf-8", newline="") as f:
        return {r["host"].lower(): r for r in csv.DictReader(f)}


def ruled(row, rules):
    """The row as host-rules.csv changes it, or None for a dead server."""
    rule = rules.get(host(row.url), {}).get("action")
    if rule == "drop":
        return None
    if rule == "mjpeg" and row.kind.split("^")[0] == "s":
        return row._replace(kind="s~mjpeg" + row.kind[1:])
    return row._replace(url=re.sub("^http:", "https:", row.url)) if rule == "https" else row


def allowed():
    """A test (country, lat, lng): is the row's country in countries_in.txt, and does it stand in none of the others?"""
    from shapely import STRtree
    from shapely.geometry import Point, shape
    with open(os.path.join(HERE, "countries_in.txt"), encoding="utf-8") as f:
        codes = {w for l in f if not l.startswith("#") for w in l.split()}
    path = os.path.join(HERE, "cache", "ne50_countries.geojson")
    if not os.path.exists(path):
        status, _, body, _ = get(BORDERS, timeout=120)
        if status != 200:
            raise SystemExit(f"{BORDERS} answered {status}")
        os.makedirs(os.path.dirname(path), exist_ok=True)
        with open(path, "wb") as f:
            f.write(body)
    with open(path, encoding="utf-8") as f:
        features = json.load(f)["features"]
    other = [shape(x["geometry"]) for x in features if x["properties"]["ISO_A2_EH"] not in codes]
    tree = STRtree(other)
    return lambda country, lat, lng: country in codes and len(tree.query(Point(lng, lat), predicate="within")) == 0


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--fresh", action="store_true")
    ap.add_argument("--replace", default="")
    ap.add_argument("--without", default="")
    ap.add_argument("--out", default=os.path.join(HERE, "out"))
    a = ap.parse_args()
    without, replace = set(a.without.split(",")) - {""}, set(a.replace.split(",")) - {""}
    rules, here = host_rules(), allowed()
    kept, urls, grid, count = [], set(), collections.defaultdict(list), collections.defaultdict(collections.Counter)

    def add(r, shipped=False):
        c = count[r.source]
        kind, _, category = r.kind.partition("^")
        way = kind[1:].removesuffix("~geo").removeprefix("~")
        if r.source in without:
            c["left out by name"] += 1; return
        if kind[0] not in LETTERS or way not in WAYS or category not in CATEGORIES or not re.match(r"https?://", r.url):
            c["kind or address"] += 1; return
        la, ln = float(r.lat), float(r.lng)
        if not (-90 <= la <= 90 and -180 <= ln <= 180) or (abs(la) < 0.01 and abs(ln) < 0.01) or not here(r.country, la, ln):
            c["position or country"] += 1; return
        if PRIVATE.match(host(r.url)):
            c["private address"] += 1; return
        r = ruled(r, rules)
        if r is None:
            c["dead server"] += 1; return
        if r.url in urls:
            c["same address"] += 1; return
        cell, new_words, new_heads = (int(la * 400), int(ln * 400)), words(r.name), headings(r.name)
        live = moving(r.kind) and "~mjpeg" not in r.kind and "~geo" not in r.kind
        for i in () if shipped else (i for dy in (-1, 0, 1) for dx in (-1, 0, 1) for i in grid[(cell[0] + dy, cell[1] + dx)]):
            old = kept[i]
            if old.source == r.source and (i >= shipped_rows or moving(old.kind) == moving(r.kind)):
                continue
            m = math.hypot((float(old.lat) - la) * 111320, (float(old.lng) - ln) * 111320 * math.cos(math.radians(la)))
            old_words = words(old.name)
            named = bool(new_words and old_words) and len(new_words & old_words) / min(len(new_words), len(old_words)) >= 0.4
            if not (m <= 8 and old.kind[0] == r.kind[0] or m <= 30 and named):
                continue
            old_heads = headings(old.name)
            if new_heads and old_heads and new_heads != old_heads:
                continue
            still = old.kind.split("^")[0] in STILLS
            if live and still:
                kept[i] = r; urls.add(r.url); c["took a still row's place"] += 1; return
            if live and not named:
                continue  # moving pictures beside moving pictures under another name are a second camera
            c["same camera"] += 1; return
        urls.add(r.url); grid[cell].append(len(kept)); kept.append(r); c["added"] += 1

    before = [] if a.fresh else read_list(SHIPPED)[1]
    for r in before:
        if r.source not in replace:
            add(r, shipped=True)
    shipped_rows = len(kept)
    files = sorted(glob.glob(os.path.join(HERE, "extra", "*.tsv")), key=lambda p: (os.path.basename(p).startswith(OTHERS), p))
    for path in files:
        with open(path, encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                if len(p) == 8:
                    add(Row(*p[:5], p[5].upper(), " ".join(p[6].split())[:80], p[7].strip()))

    kept.sort(key=lambda r: (r.country, r.source, r.lat, r.lng, r.url))
    today = datetime.date.today().strftime("%Y%m%d")
    text = f"#vela-cameras\t1\t{len(kept)}\t{today}\n" + "\n".join("\t".join(r) for r in kept) + "\n"
    os.makedirs(a.out, exist_ok=True)
    with open(os.path.join(a.out, "traffic_cameras.bin"), "wb") as f:
        f.write(gzip.compress(text.encode("utf-8"), 9, mtime=0))
    hosts = {host(r.url) for r in kept}
    with open(os.path.join(a.out, "region-hosts.tsv"), "w", encoding="utf-8", newline="\n") as f:
        f.write("#host\tcountry\tdate\n")
        for h, r in sorted(rules.items()):
            if r["action"].startswith("region=") and h in hosts:
                f.write(f"{h}\t{r['action'][7:]}\t{r['seen'][:10]}\n")
    for source, c in sorted(count.items()):
        print(source, ", ".join(f"{k} {n}" for k, n in c.items()))
    print(len(before), "->", len(kept), "cameras,", sum(moving(r.kind) for r in kept), "with moving pictures")


if __name__ == "__main__":
    main()
