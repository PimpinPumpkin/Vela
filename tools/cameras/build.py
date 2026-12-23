"""Build the app's traffic camera list from the road agencies' own lists (README.md).

  python3 sources.py run all        # each agency's list -> extra/<source>.tsv
  python3 build.py                  # extra/*.tsv -> app/src/main/assets/cameras/traffic_cameras.bin
  python3 build.py --check          # the same, after asking three cameras of every source; a source with none working is left out
  python3 build.py --without a,b    # the same, without these sources; with --check, --only c,d asks only those

A row stays when its kind is one the app can show, its address is https (or plain http on a host the app allows, HTTP_HOSTS), its position is
real, no earlier row has its address, and it is not a second row of one camera: the same kind and name within 8 m or, for a list made by
others (OTHERS), within 30 m of an agency's camera with a similar name. A live row of such a list takes the place of a still one there.
"""
import base64, collections, datetime, glob, gzip, json, math, os, random, re, sys

from net import get

HERE = os.path.dirname(os.path.abspath(__file__))
OUT = os.path.join(HERE, "..", "..", "app", "src", "main", "assets", "cameras", "traffic_cameras.bin")
KINDS = ("s", "h", "p", "s~mp4", "s~mjpeg", "s~b64json", "s~jsonpick")
CATEGORIES = ("city_street", "beach_nature", "airport", "rail", "other")
# lists made by others, read after the agencies' own
OTHERS = ("les", "it_southtyrol", "alltrafficcams_borders", "worldwatcher")
# operators with no https: app/src/main/res/xml/network_security_config.xml allows the same ones
HTTP_HOSTS = ("ss.nmroads.com", "streaming.neotel.net.mk", "www.raika.it", "www.rolbox.it")
# servers that answer a browser and refuse Vela's name: CameraImageBytes.browserHosts in the app holds the same ones
BROWSER_HOSTS = ("www.quebec511.info", "webcams.transport.nsw.gov.au", "www.trimarc.org", "informo.madrid.es", "www.trafikoa.eus")
BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36"
DIRECTIONS = {"north": "n", "south": "s", "east": "e", "west": "w", "northbound": "n", "southbound": "s", "eastbound": "e", "westbound": "w",
              "nb": "n", "sb": "s", "eb": "e", "wb": "w", "ne": "ne", "nw": "nw", "se": "se", "sw": "sw", "n": "n", "s": "s", "e": "e", "w": "w"}

Row = collections.namedtuple("Row", "lat lng kind refresh source country name url")


def host(url):
    return re.sub(r"^https?://([^/:?#]+).*", r"\1", url, flags=re.S).lower()


def rows():
    """(row, is it from a list made by others) of every row in extra/, the agencies first, in file and row order."""
    files = sorted(glob.glob(os.path.join(HERE, "extra", "*.tsv")), key=lambda p: (os.path.basename(p)[:-4] in OTHERS, p))
    for path in files:
        with open(path, encoding="utf-8") as f:
            for line in f:
                p = line.rstrip("\n").split("\t")
                if len(p) == 8:
                    yield Row(p[0], p[1], p[2], p[3], p[4], p[5].upper(), p[6].strip(), p[7].strip()), os.path.basename(path)[:-4] in OTHERS


def words(name):
    return {w for w in re.split(r"[^0-9a-z]+", name.lower()) if len(w) > 1}


def heading(name):
    """The directions a name states. Two cameras on one pole that look different ways are two cameras."""
    return {c for w in re.split(r"[^a-z0-9]+", name.lower()) for c in DIRECTIONS.get(w, "")}


def alike(a, b):
    x, y = words(a), words(b)
    return bool(x and y) and len(x & y) / min(len(x), len(y)) >= 0.4 and not (heading(a) and heading(b) and heading(a) != heading(b))


def picture(b):
    return b[:3] == b"\xff\xd8\xff" or b[:4] in (b"\x89PNG", b"GIF8", b"RIFF")


def works(row):
    kind, url = row.kind.split("^")[0], row.url
    ask = {"User-Agent": BROWSER} if host(url) in BROWSER_HOSTS else None
    if kind == "s~jsonpick":
        return get(url.split("#")[0], timeout=15)[0] == 200
    status, answer, body, _ = get(url, headers=ask, timeout=15, maxbytes=2_000 if kind == "s~mjpeg" else 400_000)
    if status != 200:
        return False
    if kind == "p":
        return True
    if kind == "h":
        return body.lstrip()[:7] == b"#EXTM3U"
    if kind == "s~mp4":
        return body[4:8] == b"ftyp"
    if kind == "s~mjpeg":
        return "multipart" in answer
    if kind == "s~b64json":
        try:
            return picture(base64.b64decode(json.loads(body)["snippet"]))
        except Exception:
            return False
    return picture(body)


def main():
    kept, why = [], collections.Counter()
    without = sys.argv[sys.argv.index("--without") + 1].split(",") if "--without" in sys.argv else []
    urls, near = set(), collections.defaultdict(list)
    for r, others in rows():
        la, ln = float(r.lat), float(r.lng)
        kind, _, category = r.kind.partition("^")
        if r.source in without:
            why["left out by name"] += 1; continue
        if kind not in KINDS or (category and category not in CATEGORIES):
            why["kind"] += 1; continue
        if not r.url.startswith("https://") and not (r.url.startswith("http://") and host(r.url) in HTTP_HOSTS):
            why["not https"] += 1; continue
        if not (-90 <= la <= 90 and -180 <= ln <= 180) or (abs(la) < 0.01 and abs(ln) < 0.01) or len(r.country) != 2:
            why["position"] += 1; continue
        if r.url in urls:
            why["same address"] += 1; continue
        cell = (round(la * 1000), round(ln * 1000))
        around = [(i, math.hypot((float(kept[i].lat) - la) * 111320, (float(kept[i].lng) - ln) * 111320 * math.cos(math.radians(la))))
                  for dy in (-1, 0, 1) for dx in (-1, 0, 1) for i in near[(cell[0] + dy, cell[1] + dx)]]
        same = [i for i, m in around if m <= 8 and kept[i].kind == r.kind and kept[i].name == r.name]
        if others and not same:
            same = [i for i, m in around if m <= 30 and alike(kept[i].name, r.name)]
        if same:
            if others and r.kind == "h" and kept[same[0]].kind == "s":
                urls.add(r.url); kept[same[0]] = r; why["still row made live"] += 1
            else:
                why["same camera"] += 1
            continue
        urls.add(r.url); near[cell].append(len(kept)); kept.append(r)
    if "--check" in sys.argv:
        by = collections.defaultdict(list)
        for r in kept:
            by[r.source].append(r)
        rnd = random.Random(1)
        dead = set()
        for source, rs in sorted(by.items()):
            if "--only" in sys.argv and source not in sys.argv[sys.argv.index("--only") + 1].split(","):
                continue
            ok = sum(works(r) for r in rnd.sample(rs, min(3, len(rs))))
            print(f"{source}\t{len(rs)}\t{ok} of {min(3, len(rs))} work", flush=True)
            if ok == 0:
                dead.add(source)
        kept = [r for r in kept if r.source not in dead]
    kept.sort(key=lambda r: (r.country, r.source, r.lat, r.lng, r.url))
    today = datetime.date.today().strftime("%Y%m%d")
    text = f"#vela-cameras\t1\t{len(kept)}\t{today}\n" + "\n".join("\t".join(r) for r in kept) + "\n"
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "wb") as f:
        f.write(gzip.compress(text.encode("utf-8"), 9, mtime=0))
    print(len(kept), "cameras,", sum(r.kind[0] == "h" for r in kept), "with video,", os.path.getsize(OUT), "bytes; left out:", dict(why))


if __name__ == "__main__":
    main()
