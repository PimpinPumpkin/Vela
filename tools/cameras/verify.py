"""Ask three cameras of every source, and three more before a source is called DEAD.

  python3 verify.py                      # the sources in extra/ -> out/verify.csv, 900 requests in about 10 minutes
  python3 verify.py --shipped            # the list that ships instead
  python3 verify.py --out DIR --only a,b --repoll 60

Per kind: a still has to be a picture, `~mp4` a video, `~mjpeg` a multipart stream, `~b64json` JSON with a picture in it; the listing of a
`~jsonpick` has to hold the camera, and the reply of a `~jsonurl` has to name a stream or a picture that then passes the check of its kind.
A playlist has to name a segment that loads. Everything is asked for as the app asks: pictures under Vela's own name, streams under the name
of Android's player. A source that refuses that name is asked once more under a browser's, and the column `browser` names its server.
NOT FROM HERE = every camera of the source plays only inside its own country (`~geo`, or a `region=` server of host-rules.csv) or its address
is Google's: never asked, never called dead. With --repoll the same stills are asked for again after so many seconds, to see if they change."""
import argparse, concurrent.futures, csv, glob, hashlib, json, os, random, re, threading, time, urllib.parse

from build import HERE, SHIPPED, Row, host, host_rules, read_list, ruled
from net import get as net_get

VELA = "VelaMaps/0.4 (+https://github.com/PimpinPumpkin/Vela)"  # VelaConfig.VELA_UA
PLAYER = "stagefright/1.2 (Linux;Android 14)"  # CameraStreamClient.userAgent
BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0 Mobile Safari/537.36"  # CameraPicture.BROWSER_UA
# the servers of CameraPicture.browserHosts, asked under a browser's name at once
BROWSER_HOSTS = {"www.quebec511.info", "webcams.transport.nsw.gov.au", "www.trimarc.org", "informo.madrid.es"}
_as = threading.local()

def lines_of(b): return [l.strip() for l in b.decode("utf-8", "replace").splitlines() if l.strip()]

def check_hls(url):
    st, ct, b, fu = get(url, maxbytes=300000)
    if st != 200 or not b.lstrip().startswith(b"#EXTM3U"): return st, "no-playlist", 0
    lines = [l for l in lines_of(b) if l[0] != "#"]
    if b"#EXT-X-STREAM-INF" in b:  # master: follow the first variant
        if not lines: return st, "empty-playlist", 0
        st, ct, b, fu = get(urllib.parse.urljoin(fu, lines[0]), maxbytes=300000)
        if st != 200: return st, "variant-fail", 0
    # The newest whole segment: a MediaMTX list opens with #EXT-X-GAP places that have no file, and the oldest one may just have been deleted.
    ll = lines_of(b); segs = [l for i, l in enumerate(ll) if l[0] != "#" and "#EXT-X-GAP" not in ll[max(0, i - 3):i]]
    if not segs: return st, "empty-playlist", 0
    st3, ct3, b3, _ = get(urllib.parse.urljoin(fu, segs[-1]), maxbytes=400000)
    return st3, ct3[:30], len(b3)


def get(url, **kw):
    ua = BROWSER if getattr(_as, "browser", False) or host(url) in BROWSER_HOSTS else _as.name
    return net_get(url, headers={"User-Agent": ua}, timeout=15, seconds=25, **kw)


RULES = host_rules()
REGION = {h for h, r in RULES.items() if r["action"].startswith("region=")}

def pick_media(body, stream):
    """The address the app takes from a jsonurl reply (CameraPicture.streamIn, pictureIn): the first .m3u8, else .mp4; for a picture the last image."""
    found = []
    def walk(e):
        if isinstance(e, dict): [walk(v) for v in e.values()]
        elif isinstance(e, list): [walk(v) for v in e]
        elif isinstance(e, str) and e.lower().startswith(("https://", "http://")): found.append(e)
    try: walk(json.loads(body))
    except ValueError: return None
    ends = lambda *x: [u for u in found if u.split("?")[0].split("#")[0].lower().endswith(x)]
    return next(iter(ends(".m3u8") or ends(".mp4")), None) if stream else next(iter(ends(".jpg", ".jpeg", ".png", ".gif", ".webp")[::-1]), None)

def not_from_here(r):
    """Why a row cannot be judged from this network, or "": it plays in one country only, or its address is Google's (never asked by a script)."""
    host = urllib.parse.urlsplit(r[7]).netloc.lower().split(":")[0]
    if "~geo" in r[2] or host in REGION: return "plays only inside " + r[5]
    if r[2][:1] == "y" or re.search(r"(^|\.)(youtube(-nocookie)?\.com|youtu\.be|google\.[a-z.]+|googleapis\.com|googleusercontent\.com)$", host): return "Google, not asked"
    return ""

def is_image(ct, b): return ("image" in ct or b[:2] == b"\xff\xd8" or b[:4] == b"\x89PNG" or b[:3] == b"GIF" or b[8:12] == b"WEBP") and len(b) > 1000

def check(r):
    """One camera: (good, what it answered, the picture's bytes for the second look or None)."""
    url = r[7]; base, _, resolver = r[2].split("^")[0].removesuffix("~geo").partition("~")
    _as.name = PLAYER if base == "h" and resolver != "jsonurl" or resolver == "mp4" else VELA
    if resolver == "jsonpick":
        st, ct, b, _ = get(url.split("#")[0]); return st == 200 and url.split("id=")[-1].encode() in b, (st, "listing", len(b)), None
    if base == "p":  # the page answering is all there is to check
        st, ct, b, _ = get(url, maxbytes=20000); return st == 200, (st, "page", len(b)), None
    if resolver == "jsonurl":
        st, ct, b, _ = get(url + ("&" if "?" in url else "?") + f"_={int(time.time() // 60)}"); url = pick_media(b, base == "h") if st == 200 else None
        if not url: return False, (st, "no address in the reply", len(b)), None
        if base == "h": _as.name = PLAYER
    if base == "h" and not url.split("?")[0].lower().endswith(".mp4"):
        st, ct, n = check_hls(url); return st == 200 and n > 1000, (st, ct, n), None
    st, ct, b, _ = get(url, maxbytes=60_000 if resolver == "mjpeg" else 3_000_000); info = (st, ct[:20], len(b))
    if resolver == "b64json": return st == 200 and b'"snippet"' in b and len(b) > 3000, info, None
    if resolver == "mp4" or base == "h": return st == 200 and ("video" in ct or b[4:8] == b"ftyp") and len(b) > 3000, info, None
    if resolver == "mjpeg": return st == 200 and ("multipart" in ct or "image" in ct), info, None
    if not (st == 200 and is_image(ct, b)): return False, info, None
    return True, info, b

def check_twice(r):
    """[check], and once more under a browser's name when the server refuses the app's. The fourth value is that server, or ""."""
    _as.browser = False
    good, info, b = check(r)
    if good or host(r[7]) in BROWSER_HOSTS or info[0] not in (0, 200, 400, 401, 403, 406, 418, 429, 451, 503): return good, info, b, ""
    _as.browser = True
    try: again = check(r)
    finally: _as.browser = False
    return (*again, host(r[7])) if again[0] else (good, info, b, "")

def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--shipped", action="store_true"); ap.add_argument("--only", default=""); ap.add_argument("--repoll", type=int, default=0)
    ap.add_argument("--out", default=os.path.join(HERE, "out")); a = ap.parse_args()
    by = {}; first = {}; only = set(a.only.split(",")) - {""}
    rows = read_list(SHIPPED)[1] if a.shipped else [
        Row(*l.rstrip("\n").split("\t")) for p in sorted(glob.glob(os.path.join(HERE, "extra", "*.tsv"))) for l in open(p, encoding="utf-8") if l.count("\t") == 7]
    for r in rows:
        if not only or r.source in only: by.setdefault(r.source, []).append(ruled(r, RULES))
    by = {s: [r for r in rs if r] for s, rs in by.items() if any(rs)}  # without the rows of dead servers
    def judge(src, all_rows):
        rows = [r for r in all_rows if not not_from_here(r)]
        got = {"source": src, "status": "NOT FROM HERE", "sampled": 0, "ok": 0, "browser": "", "notes": not_from_here(all_rows[0]), "sample_url": all_rows[0][7][:120], "changed": ""}
        if not rows: return got
        sample = random.Random(src).sample(rows, min(6, len(rows))); ok = n = 0; notes = []; browser = set()
        for r in sample:
            if n >= 3 and ok: break  # three are enough, but a source is called dead only when three more fail too
            good, info, b, refused = check_twice(r); n += 1; ok += bool(good); notes.append("/".join(map(str, info)))
            if refused: browser.add(refused)
            if b: first[(src, r[7])] = hashlib.md5(b).hexdigest()
        got.update(status="WORKS" if ok == n else "PARTIAL" if ok else "DEAD", sampled=n, ok=ok, browser=" ".join(sorted(browser)), notes=" | ".join(notes), sample_url=rows[0][7][:120])
        print(got["status"], src, f"{ok}/{n}", got["browser"], got["notes"][:150], flush=True); return got
    with concurrent.futures.ThreadPoolExecutor(12) as pool:  # net.py keeps the pace (3 a second, 1 a second per host); this only stops one silent host from holding up the rest
        res = list(pool.map(lambda kv: judge(*kv), by.items()))
    if a.repoll and first:
        time.sleep(a.repoll); _as.name = VELA
        changed = {}
        for (src, url), h in first.items():
            st, ct, b, _ = get(url, maxbytes=3_000_000)
            changed.setdefault(src, []).append(st == 200 and hashlib.md5(b).hexdigest() != h)
        for r in res: r["changed"] = f"{sum(changed.get(r['source'], []))}/{len(changed.get(r['source'], []))}"
    os.makedirs(a.out, exist_ok=True)
    with open(os.path.join(a.out, "verify.csv"), "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["source", "status", "sampled", "ok", "changed", "browser", "notes", "sample_url"]); w.writeheader(); w.writerows(res)
    print({k: sum(r["status"] == k for r in res) for k in ("WORKS", "PARTIAL", "DEAD", "NOT FROM HERE")})

if __name__ == "__main__": main()
