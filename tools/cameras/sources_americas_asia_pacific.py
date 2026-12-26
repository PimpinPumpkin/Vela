"""More adapters, for the Americas, Asia and the Pacific: the same rows as sources.py, `{source: rows}` from each.

  python3 sources_americas_asia_pacific.py list
  python3 sources_americas_asia_pacific.py run NAME [NAME...]     # writes extra/<source>.americas_asia_pacific.tsv
  python3 sources_americas_asia_pacific.py run all

An adapter writes every camera its operator lists; verify.py then says which sources work. `~geo` after the letter or the way to the picture:
the server answers only inside the row's country.
"""
import collections, html, json, os, re, sys, time, urllib.parse
from lib import clean, get, row, write_rows

HERE = os.path.dirname(os.path.abspath(__file__))
EXTRA = os.path.join(HERE, "extra")
ADAPTERS = {}
def adapter(f): ADAPTERS[f.__name__] = f; return f

def text(url, data=None, headers=None, enc="utf-8", timeout=60):
    st, ct, b, _ = get(url, headers=headers, data=data, timeout=timeout)
    if st != 200: raise RuntimeError(f"{url} -> {st} {b[:100]!r}")
    return b.decode(enc, "replace")
def js(url, **kw): return json.loads(text(url, **kw))

# ---- Castle Rock CARS 511 (the states' own camera service) ------------------------------------------------------------------
CARS = {"ne": "NE", "in": "IN", "ks": "KS", "ia": "IA", "ma": "MA", "mn": "MN", "co": "CO"}
@adapter
def cars_v1():
    """https://<state>tg.carsprogram.org/cameras_v1/api/cameras. Every view: HLS (type WMP) or the still. Massachusetts streams carry an
    access key of a third party (trafficland), so only the state's own preview still is used there."""
    out = collections.defaultdict(list)
    for st in CARS:
        try: j = js(f"https://{st}tg.carsprogram.org/cameras_v1/api/cameras")
        except RuntimeError as e: print("  cars", st, e); continue
        for c in j:
            if not c.get("public", True) or c.get("active") is False: continue
            lo = c["location"]
            many = len(c.get("views", [])) > 1
            for v in c.get("views", []):
                nm = c["name"] + (" " + v["name"] if many and v.get("name") and v["name"] != c["name"] else "")
                u = v.get("url") or ""
                if v.get("type") == "WMP" and ".m3u8" in u: k, r = "h", 30
                elif "key=" in u or v.get("type") == "MJPEG": u, k, r = v.get("videoPreviewUrl") or "", "s", 60
                else: k, r = "s", 300
                if u.startswith("http"): out["cars-" + st].append(row(lo["latitude"], lo["longitude"], k, r, "cars-" + st, "US", nm, u))
    return out

# ---- shared 511 platform (List/GetData/Cameras): open HLS where the state offers it, and every view of a site -------------------
IBI = {"az511": ("az511.gov", "US"), "la511": ("511la.org", "US"), "ak511": ("511.alaska.gov", "US"), "pa511": ("www.511pa.com", "US"), "ga511": ("511ga.org", "US"),
       "fl511": ("fl511.com", "US"), "wi511": ("www.511wi.gov", "US"), "id511": ("511.idaho.gov", "US"), "nvroads": ("nvroads.com", "US"), "udot": ("udottraffic.utah.gov", "US"),
       "drivenc": ("drivenc.gov", "US"), "ne511": ("newengland511.org", "US"), "ctroads": ("www.ctroads.org", "US"), "ab511": ("511.alberta.ca", "CA"), "on511": ("511on.ca", "CA"),
       "mb511": ("www.manitoba511.ca", "CA"), "nb511": ("511.gnb.ca", "CA"), "nl511": ("511nl.ca", "CA"), "sk511": ("hotline.gov.sk.ca", "CA"), "ns511": ("511.novascotia.ca", "CA"),
       "yt511": ("511yukon.ca", "CA"), "pe511": ("511.gov.pe.ca", "CA")}
def ibi_list(host):
    def page(s, n):
        q = json.dumps({"columns": [{"data": None, "name": ""}, {"name": "sortId", "s": True}], "order": [{"column": 1, "dir": "asc"}], "start": s, "length": n, "search": {"value": ""}})
        return js(f"https://{host}/List/GetData/Cameras?query=" + urllib.parse.quote(q) + "&lang=en-US")
    out = {}; s = 0; tot = 1
    while s < tot:
        j = page(s, 100); tot = j.get("recordsTotal", 0)
        for c in j["data"]: out[c["id"]] = c
        s += 100
    return list(out.values())
def ibi_rows(src, host, cc, cams):
    """A stream is used only when the platform itself marks it as open (isVideoAuthRequired false). Views of one pole keep their own row
    when their description says which way they look; views without a description stay with the first one."""
    out = []
    for c in cams:
        m = re.search(r"POINT \((-?[\d.]+) (-?[\d.]+)\)", ((c.get("latLng") or {}).get("geography") or {}).get("wellKnownText", ""))
        if not m: continue
        seen = set()
        for im in c.get("images", []):
            if im.get("disabled") or im.get("blocked"): continue
            d = clean(im.get("description")); d = "" if d in ("N/A", "-") else d
            t = re.search(r"traveling (\w+bound)", d); d = t.group(1) if t else d
            base = clean(c.get("location") or c.get("roadway"))
            nm = d if d and base and base.lower() in d.lower() else (base + (" " + d if d and d != base else ""))
            if nm in seen: nm += f" view {len(seen) + 1}"
            seen.add(nm)
            v = im.get("videoUrl") or ""
            if ".m3u8" in v and not im.get("isVideoAuthRequired") and not im.get("videoDisabled"): out.append(row(m.group(2), m.group(1), "h", 30, src, cc, nm, v))
            elif im.get("imageUrl"): out.append(row(m.group(2), m.group(1), "s", 60, src, cc, nm, "https://" + host + im["imageUrl"]))
    return out
@adapter
def ibi511():
    out = {}
    for src, (host, cc) in IBI.items():
        try: out[src] = ibi_rows(src, host, cc, ibi_list(host))
        except RuntimeError as e: print("  ibi", src, e)
    return out

# ---- Iteris ATIS (Montana, South Dakota): every view of a site ------------------------------------------------------------------
@adapter
def iteris_views():
    out = collections.defaultdict(list)
    for st, src in (("mt", "mt511"), ("sd", "sd511")):
        j = js(f"https://{st}.cdn.iteris-atis.com/geojson/icons/metadata/icons.cameras.geojson")
        for f in j["features"]:
            ln, la = f["geometry"]["coordinates"][:2]
            for c in f["properties"].get("cameras", []):
                d = clean(c.get("description")); w = clean(c.get("direction") or (c.get("name") or "").replace("Camera ", ""))
                if c.get("image"): out[src].append(row(la, ln, "s", 300, src, "US", d + ("" if not w or w.lower() in d.lower() else " " + w), c["image"]))
    return out

# ---- USGS river and coast cameras ----------------------------------------------------------------------------------------------
@adapter
def usgs_nims():
    """USGS National Imagery Management System (HIVIS). `<camId>_newest.jpg` is overwritten with every picture; cameras without a picture for two days stay out."""
    out = []; old = time.strftime("%Y-%m-%dT%H:%M:%S", time.gmtime(time.time() - 2 * 86400))
    for c in js("https://api.waterdata.usgs.gov/nims/v0/cameras"):
        if c.get("hideCam") or (c.get("newestImageDT") or "") < old or not c.get("smallDir") or not c.get("lat"): continue
        out.append(row(c["lat"], c["lng"], "s^beach_nature", 900, "usgs-river", "US", c.get("camName") or c["camId"], c["smallDir"].rstrip("/") + "/" + c["camId"] + "_newest.jpg"))
    return {"usgs-river": out}

# ---- New York 511 (Castle Rock, new site), West Virginia ------------------------------------------------------------------------
@adapter
def nysdot():
    out = []
    for f in js("https://api-511x-nysdot.carsprogram.org/cameras/map-features")["features"]:
        p = f["properties"]; ln, la = f["geometry"]["coordinates"][:2]
        for v in p.get("views", []):
            u = v.get("url") or ""
            if v.get("broken") or not u.startswith("http") or "key=" in u: continue
            out.append(row(la, ln, "h" if ".m3u8" in u else "s", 30 if ".m3u8" in u else 60, "ny511", "US", p.get("name"), u))
    return {"ny511": out}

@adapter
def wv511():
    t = text("https://wv511.org/wsvc/gmap.asmx/buildCamerasJSONjs"); i = t.index("var camera_data = ") + 18
    j, _ = json.JSONDecoder().raw_decode(t[i:]); out = []
    for c in j["cams"]:
        m = re.search(r"\](.*?)<span", c.get("description") or "")
        out.append(row(c["start_lat"], c["start_lng"], "h", 30, "wv511", "US", html.unescape(m.group(1)) if m else c["title"], f"https://vtc1.roadsummary.com/rtplive/{c['md5']}/playlist.m3u8"))
    return {"wv511": out}

# ---- Queensland flood cameras (state feed that gathers the councils' cameras) ----------------------------------------------------
@adapter
def qld_flood():
    j = js("https://data.qldtraffic.qld.gov.au/floodcameras.geojson")
    return {"qld-flood": [row(f["geometry"]["coordinates"][1], f["geometry"]["coordinates"][0], "s^beach_nature", 300, "qld-flood", "AU", f["properties"].get("description"), f["properties"]["image_url"])
                          for f in j["features"] if f["properties"].get("image_url")]}

# ---- Indonesia -------------------------------------------------------------------------------------------------------------------
@adapter
def bpjt():
    """Toll road authority BPJT, page "CCTV Jalan Tol": the streams of every toll road company with their positions."""
    t = text("https://bpjt.pu.go.id/cctv/"); i = t.index("const allStreams =") + 18
    j, _ = json.JSONDecoder().raw_decode(t[i:].lstrip()); out = []
    for c in (x for v in j.values() for x in v):
        u = c.get("streamhls") or c.get("stream") or ""
        try: la, ln = float(c["lat"]), float(c["lon"])
        except (TypeError, ValueError): continue
        if la > 0 and ln < 0: la, ln = ln, la
        if not (-11.5 < la < 6.5 and 94.5 < ln < 141.5): continue
        nm = c.get("nama_km") or c.get("nama_segment")
        nm = nm if (c.get("nama_ruas") or "").lower() in nm.lower() else f"{nm} ({c['nama_ruas'].title()})"
        if ".m3u8" in u: out.append(row(la, ln, "h", 30, "bpjt", "ID", nm, u))
        elif c.get("protocol") == "mjpg" and u.startswith("http"): out.append(row(la, ln, "s~mjpeg", 30, "bpjt", "ID", nm, u))
    return {"bpjt": out}

@adapter
def bandung():
    j = js("https://pelindung.bandung.go.id:8443/api/cek")
    return {"bandung": [row(c["lat"], c["lng"], "h", 30, "bandung", "ID", re.sub(r"^CCTV ", "", c["cctv_name"]).title(), c["stream_cctv"]) for c in j
                        if ".m3u8" in (c.get("stream_cctv") or "") and re.match(r"-?\d", c.get("lat") or "")]}

# ---- Taiwan ----------------------------------------------------------------------------------------------------------------------
def _tw_xml(url):
    t = text(url)
    return [{k: html.unescape(v) for k, v in re.findall(r"<(\w+)>([^<]*)</\1>", s)} for s in re.findall(r"<CCTV>(.*?)</CCTV>", t, re.S)]
@adapter
def tw_thb():
    """Highway Bureau: every provincial highway camera. The stream address answers multipart MJPEG, `/snapshot` the still."""
    out = []
    for c in _tw_xml("https://cctv-maintain.thb.gov.tw/opendataCCTVs.xml"):
        nm = f"{c.get('RoadName', '')} {c.get('LocationMile', '')} {c.get('SurveillanceDescription', '')}"
        d = c.get("RoadDirection", "")
        out.append(row(c["PositionLat"], c["PositionLon"], "s~mjpeg", 30, "tw-thb", "TW", nm if not d or f"({d})" in nm else f"{nm} ({d})", c["VideoStreamURL"]))
    return {"tw-thb": out}

TW_DIR = {"N": "North", "S": "South", "E": "East", "W": "West", "NE": "NE", "NW": "NW", "SE": "SE", "SW": "SW"}
def _tdx(what):
    """The ministry's TDX service answers about ten list calls a day without an account; more needs the free key (tdx.transportdata.tw/register)."""
    return js("https://tdx.transportdata.tw/api/basic/v2/Road/Traffic/CCTV/" + (what if what in ("Freeway", "Highway") else "City/" + what) + "?%24format=JSON")["CCTVs"]
def _tw_name(c):
    s = c.get("RoadSection") or {}
    n = c.get("SurveillanceDescription") or " ".join(x for x in (c.get("RoadName"), c.get("LocationMile"), "-".join(v for v in (s.get("Start"), s.get("End")) if v)) if x)
    d = TW_DIR.get((c.get("RoadDirection") or "").strip(), "")
    return (n + (" " + d if d else "")).strip() or c["CCTVID"]
@adapter
def tw_freeway():
    """Freeway Bureau MJPEG streams. The stream hosts answer only inside Taiwan (checked from two probes there on 2026-12-22): kind mark ~geo."""
    return {"tw-freeway": [row(c["PositionLat"], c["PositionLon"], "s~mjpeg~geo", 30, "tw-freeway", "TW", _tw_name(c), c["VideoStreamURL"]) for c in _tdx("Freeway")]}
@adapter
def tw_taichung():
    """Taichung: the listed address is a page around the stream; the page is read once per camera to get the MJPEG address."""
    out = []
    for c in _tdx("Taichung"):
        try: t = text(c["VideoStreamURL"])
        except RuntimeError: continue
        m = re.search(r'<img[^>]+src="(https?://[^"]+)"', t)
        if m: out.append(row(c["PositionLat"], c["PositionLon"], "s~mjpeg", 30, "tw-taichung", "TW", _tw_name(c), m.group(1)))
    return {"tw-taichung": out}
@adapter
def tw_cities_open():
    """Cities whose MJPEG hosts answer from abroad: Hsinchu County, Keelung."""
    return {"tw-" + s: [row(c["PositionLat"], c["PositionLon"], "s~mjpeg", 30, "tw-" + s, "TW", _tw_name(c), c["VideoStreamURL"]) for c in _tdx(w) if c.get("VideoStreamURL")]
            for w, s in (("HsinchuCounty", "hsinchu-cty"), ("Keelung", "keelung"))}
@adapter
def tw_cities_region():
    """Cities whose hosts answer only inside Taiwan (kind mark ~geo). Taipei and New Taipei hand the stream out through their own player page
    (Taipei prepares it per viewer and stops after 150 seconds), so the page is embedded."""
    out = {"tw-tainan": [row(c["PositionLat"], c["PositionLon"], "s~mjpeg~geo", 30, "tw-tainan", "TW", _tw_name(c), c["VideoStreamURL"]) for c in _tdx("Tainan")]}
    ka = []
    for c in _tdx("Kaohsiung"):
        m = re.match(r"(https://[^/]+)/stream/\?n=(\w+)", c["VideoStreamURL"])
        ka.append(row(c["PositionLat"], c["PositionLon"], "h~geo" if m else "p~geo" if "player.html" in c["VideoStreamURL"] else "s~mjpeg~geo", 30, "tw-kaohsiung", "TW", _tw_name(c), f"{m.group(1)}/stream/hls/hls/{m.group(2)}.m3u8" if m else c["VideoStreamURL"]))
    out["tw-kaohsiung"] = ka
    for w, s in (("Taipei", "taipei"), ("NewTaipei", "newtaipei")):
        out["tw-" + s] = [row(c["PositionLat"], c["PositionLon"], "p~geo", 60, "tw-" + s, "TW", _tw_name(c), c["VideoStreamURL"]) for c in _tdx(w)]
    return out

# ---- ALERTCalifornia -------------------------------------------------------------------------------------------------------------
@adapter
def alertca():
    """UC San Diego ALERTCalifornia lookout cameras. Pictures CC BY-NC-ND 4.0 with the credit ALERTCalifornia | UC San Diego. Cameras whose last frame is older than a day stay out."""
    out = []
    for f in js("https://cameras.alertcalifornia.org/public-camera-data/all_cameras-v3.json")["features"]:
        p = f["properties"]; g = (f.get("geometry") or {}).get("coordinates") or []
        if len(g) < 2 or not p.get("stream_ids") or (p.get("last_frame_ts") or 0) < time.time() - 86400: continue
        out.append(row(g[1], g[0], "s^beach_nature", 60, "alertcalifornia", "US", p["name"], f"https://cameras.alertcalifornia.org/public-camera-data/{p['stream_ids'][0]}/latest-frame.jpg"))
    return {"alertcalifornia": out}

# ---- Hong Kong Observatory weather photos ----------------------------------------------------------------------------------------
HKO = {"LFS": (22.4689, 113.9836), "WLP": (22.4667, 114.0089), "ELC": (22.5075, 114.1239), "KFB": (22.4322, 114.1206), "TPK": (22.4425, 114.1842), "TLC": (22.3681, 114.0139),
       "SK2": (22.3742, 114.2744), "SKG": (22.3743, 114.2746), "CWB": (22.2633, 114.2997), "CWA": (22.2635, 114.2999), "KS2": (22.3703, 114.3125), "KLT": (22.3350, 114.1847),
       "HK2": (22.3019, 114.1742), "HKO": (22.3021, 114.1744), "IC2": (22.3033, 114.1600), "IC1": (22.3035, 114.1602), "CP1": (22.2889, 114.1558), "HMM": (22.2867, 114.1617),
       "VPB": (22.2642, 114.1550), "VPA": (22.2644, 114.1552), "GSI": (22.2583, 114.1736), "SWH": (22.2822, 114.2217), "SLW": (22.2911, 113.9069), "DNL": (22.2911, 114.0433),
       "PE2": (22.2913, 114.0435), "CS1": (22.2317, 113.9542), "CS2": (22.2319, 113.9544), "CCH": (22.2011, 114.0267), "CCE": (22.2103, 114.0292), "LAM": (22.2261, 114.1086),
       "WL2": (22.1822, 114.3033), "WGL": (22.1824, 114.3035)}
@adapter
def hko():
    """The page lists code, place and direction; positions are those of the weather stations the cameras stand at."""
    t = text("https://www.hko.gov.hk/en/wxinfo/ts/index_webcam.htm"); out = []
    for c, n, d in re.findall(r'\["([A-Z0-9]+)",\s*"([^"]*)",\s*"([^"]*)"\]', t):
        if c in HKO: out.append(row(*HKO[c], "s^beach_nature", 300, "hko", "HK", f"{n}, {d}", f"https://www.hko.gov.hk/wxinfo/aws/hko_mica/{c.lower()}/latest_{c}.jpg"))
    return {"hko": out}

# ---- New Zealand: Horizons Regional Council ----------------------------------------------------------------------------------------
@adapter
def nz_horizons():
    j = js("https://services1.arcgis.com/VuN78wcRdq1Oj69W/arcgis/rest/services/Webcams_Feed/FeatureServer/0/query?where=Published%3D1&outFields=*&f=json")
    return {"nz-horizons": [row(a["Latitude"], a["Longitude"], "s^beach_nature", 300, "nz-horizons", "NZ", a["Name"], a["Link"].replace(":///", "://")) for a in (f["attributes"] for f in j["features"]) if a.get("Latitude") and (a.get("Link") or "").startswith("http")]}

# ---- NOAA buoy cameras -------------------------------------------------------------------------------------------------------------
@adapter
def ndbc():
    """Sea pictures of the NOAA buoys; buoycam.php always answers the newest one of a station."""
    return {"noaa-buoycam": [row(c["lat"], c["lng"], "s^beach_nature", 1800, "noaa-buoycam", "US", c["name"].title(), f"https://www.ndbc.noaa.gov/buoycam.php?station={c['id']}")
                             for c in js("https://www.ndbc.noaa.gov/buoycams.php") if c.get("img")]}

# ---- Transport for NSW: maritime web cameras (their own player page) ------------------------------------------------------------------
@adapter
def nsw_maritime():
    j = js("https://opendata.transport.nsw.gov.au/data/dataset/8a7bf1ca-6c3c-447f-94eb-4205069a81db/resource/0a414134-8f38-4c12-854c-f5b02f67b25f/download/maritime_web_camera.geojson")
    return {"nsw-maritime": [row(f["geometry"]["coordinates"][1], f["geometry"]["coordinates"][0], "p^beach_nature", 60, "nsw-maritime", "AU", f["properties"]["LOCATION"], f["properties"]["LIVE_FEED"])
                             for f in j["features"] if (f["properties"].get("LIVE_FEED") or "").startswith("http")]}

# ---- Chile: aerodrome cameras of the civil aviation authority ----------------------------------------------------------------------
@adapter
def cl_dgac():
    """DGAC: picture addresses change with every picture, so the authority's own page of one camera is embedded. Positions: OurAirports (public domain)."""
    import csv, io
    pos = {r["ident"]: (r["latitude_deg"], r["longitude_deg"]) for r in csv.DictReader(io.StringIO(text("https://davidmegginson.github.io/ourairports-data/airports.csv"))) if r["iso_country"] in ("CL", "AQ")}
    t = text("https://aipchile.dgac.gob.cl/camara/"); out = []; ap = None; state = ""
    ways = {"Norte": "North", "Sur": "South", "Este": "East", "Oeste": "West", "N-Este": "NE", "N-Oeste": "NW", "S-Este": "SE", "S-Oeste": "SW"}
    for m in re.finditer(r'designador/([A-Z]{4})" title="([^"]*)"|camara_box (\w+) ?">|/camara/show/id/(\d+)" title="Ver c&aacute;mara ([^"]*)"', t):
        if m.group(1): ap = (m.group(1), html.unescape(m.group(2)))
        elif m.group(3): state = m.group(3)
        elif ap and ap[0] in pos and state == "operativa":
            d = html.unescape(m.group(5)); d = ways.get(d, d)
            out.append(row(*pos[ap[0]], "p^airport", 600, "cl-dgac", "CL", f"{ap[1]} {d}", f"https://aipchile.dgac.gob.cl/camara/show/id/{m.group(4)}"))
    return {"cl-dgac": out}

# ---- Indonesia: the camera portals of cities and regencies (cctv.<name>.go.id), open HLS with positions ---------------------------------
@adapter
def id_cities():
    out = {}
    def put(src, rows): out[src] = rows
    def city(f):
        try: f()
        except Exception as e: print("  id_cities", f.__name__, repr(e)[:140])
    def h(src, la, ln, name, url, kind="h"): return row(la, ln, kind, 30, src, "ID", name, url)
    @city
    def indramayu():
        t = html.unescape(text("https://cctv.indramayukab.go.id/")).replace("\\/", "/"); r = {}
        for m in re.finditer(r'"mediamtx_path":"([^"]+)"(.{0,400}?)"latitude":"(-?[\d.]+)","longitude":"([\d.]+)"', t, re.S):
            loc = re.search(r'"location":"([^"]*)"', m.group(2)); r[m.group(1)] = h("id-indramayu", m.group(3), m.group(4), (loc and loc.group(1)) or m.group(1).replace("-", " ").title(), f"https://cctv.indramayukab.go.id/hls-stream/{m.group(1)}/index.m3u8")
        put("id-indramayu", list(r.values()))
    @city
    def kuningan():
        t = text("https://cctv.kuningankab.go.id/")
        put("id-kuningan", [h("id-kuningan", a, b, html.unescape(n).title(), f"https://cctv.kuningankab.go.id/stream/{s}/playlist.m3u8") for a, b, n, s in
                            re.findall(r'addCameraMarker\(\s*(-?[\d.]+),\s*([\d.]+),\s*"([^"]*)",\s*"([^"]*)"', t)])
    @city
    def pekalongan():
        put("id-pekalongan", [h("id-pekalongan", c["latitude"], c["longitude"], c["nama"].replace("CCTV ", ""), c["stream_url"].rstrip("/") + "/index.m3u8") for c in js("https://cctv.pekalongankab.go.id/cctv-json")
                              if c.get("status") == "aktif" and c.get("latitude")])
    @city
    def salatiga():
        t = html.unescape(text("https://cctv.salatiga.go.id/")).replace("\\/", "/")
        r = {m.group(2): h("id-salatiga", m.group(3), m.group(4), m.group(1), m.group(2)) for m in re.finditer(r'"nama":"([^"]*)","lokasi":"[^"]*","tautan":"([^"]+\.m3u8)".{0,300}?"lat":"(-?[\d.]+)","lng":"([\d.]+)"', t)}
        put("id-salatiga", list(r.values()))
    @city
    def sukoharjo():
        t = text("https://cctv-dishub.sukoharjokab.go.id/").replace("\\/", "/")
        r = {m.group(4): h("id-sukoharjo", m.group(2), m.group(3), m.group(1), "https://www.youtube.com/embed/" + m.group(4), "p") for m in re.finditer(r'"nama":"([^"]*)","slug":"[^"]*","lat":(-?[\d.]+),"lng":([\d.]+),"youtube":"[^"]*?embed/([\w-]{11})', t)}
        put("id-sukoharjo", list(r.values()))
    @city
    def karanganyar():
        t = text("https://cctv.karanganyarkab.go.id/assets/js/cameras.js?v=87.0")
        put("id-karanganyar", [h("id-karanganyar", b, c, a, "https://cctv.karanganyarkab.go.id" + u) for a, b, c, u in
                               re.findall(r'name:\s*"([^"]*)".*?lat:\s*(-?[\d.]+),\s*lng:\s*([\d.]+).*?hls_url:\s*"([^"]+)"', t, re.S)])
    @city
    def cirebon():
        put("id-cirebon", [h("id-cirebon", c["lat"], c["lon"], c["name"], f"https://cctv.cirebonkota.go.id/hls/{c['slug']}/index.m3u8") for c in js("https://cctv.cirebonkota.go.id/api/status") if c.get("online") and c.get("lat")])
    @city
    def kebumen():
        put("id-kebumen", [h("id-kebumen", c["lat"], c["long"], c["nama"], c["cctv_links_hls"]) for c in js("https://cctv.kebumenkab.go.id/index.php/web/get_cctv")
                           if c.get("akses_publik") == "1" and c.get("active") == "1" and (c.get("cctv_links_hls") or "").endswith(".m3u8") and c.get("lat")])
    @city
    def temanggung():
        r = []
        for c in js("https://cctv.temanggungkab.go.id/api/public/map")["data"]:
            if c.get("status") != "online": continue
            d = js("https://cctv.temanggungkab.go.id/api/public/cctvs/" + c["id"]); d = d.get("data", d); u = d.get("hls_url") or ""
            if ".m3u8" in u: r.append(h("id-temanggung", c["latitude"], c["longitude"], c["name"].replace("CCTV ", ""), urllib.parse.urljoin("https://cctv.temanggungkab.go.id", u)))
        put("id-temanggung", r)
    @city
    def rembang():
        r = []
        for c in js("https://smartcity.rembangkab.go.id/api/v1/cctv")["data"]:
            m = re.match(r"\s*(-?[\d.]+),\s*([\d.]+)", c.get("coordinate") or ""); u = c.get("image_preview") or ""
            if m and c.get("is_active") and u.endswith(".jpg"): r.append(row(m.group(1), m.group(2), "s", 60, "id-rembang", "ID", c["name"], u))
        put("id-rembang", r)
    return out

# ---- Mississippi: every camera site of MDOTtraffic -------------------------------------------------------------------------------------
@adapter
def ms_mdot():
    """The map's own list (488 sites), then one page per site for the names of its streams."""
    out = []; seen = set()
    for c in js("https://www.mdottraffic.com/default.aspx/LoadCameraData", data=b"{}", headers={"Content-Type": "application/json"})["d"]:
        m = re.search(r"site=(\d+)", c.get("framehtml") or "")
        if not m or not c.get("lat"): continue
        try: t = text("https://www.mdottraffic.com/mapbubbles/camerasite.aspx?site=" + m.group(1))
        except RuntimeError: continue
        names = re.findall(r"switchImage\('(https://streaming\w+\.mdottraffic\.com)/thumbnail\?application=rtplive&(?:amp;)?streamname=([\w.-]+?\.stream)[^']*',\s*'[^']*',\s*'([^']*)'", t)
        for h, s, title in names or [(h, s, c["tooltip"]) for h, s in re.findall(r"(https://streaming\w+\.mdottraffic\.com)/thumbnail\?application=rtplive&(?:amp;)?streamname=([\w.-]+?\.stream)", t)[:1]]:
            if s in seen: continue
            seen.add(s); out.append(row(c["lat"], c["lon"], "h", 30, "msdot", "US", html.unescape(title), f"{h}/rtplive/{s}/playlist.m3u8"))
    return {"msdot": out}

# ---- South Korea: city traffic centres not in the list yet (the lists their own maps load; no key) ---------------------------------------
@adapter
def kr_cities():
    out = {}; X = {"X-Requested-With": "XMLHttpRequest", "Content-Type": "application/x-www-form-urlencoded; charset=UTF-8"}
    def put(src, rows): out[src] = [row(la, ln, "h", 30, src, "KR", n, u) for la, ln, n, u in rows if u and ".m3u8" in u and la and ln]
    for src, f in {
        "kr-asan": lambda: [(c["latitude"], c["longitude"], re.sub(r"\(아산시 교통정보센터\)$", "", c["installLocation"]), c["hlsAddr"]) for c in js("https://its.asan.go.kr/api/cctv/list.do?type=1", headers=X)["list"]],
        "kr-yeosu": lambda: [(c["Y_CRDN"], c["X_CRDN"], c["CCTV_NM"], c["HTTPADDR"]) for c in js("https://its.yeosu.go.kr/getCctvListOnMap", data=b"a=1", headers=X)["data"]["resultList"]],
        "kr-jecheon": lambda: [(c["Y_CRDN"], c["X_CRDN"], c["CCTV_NM"], c["HTTPADDR"]) for c in js("https://its.jecheon.go.kr/traffic/getCctvList.do", data=b"keyword=", headers=X)["resultList"]],
        "kr-gumi": lambda: [(c["y_crdn"], c["x_crdn"], c["istl_lctn_nm"], c["strm_http_addr"]) for c in js("https://its.gumi.go.kr/common/getCctvCtlr.do", data=b"a=1", headers=X) if c.get("del_yn") != "Y"],
        "kr-gwangyang": lambda: [(c["ycrdn"], c["xcrdn"], c["cctvNm"], c.get("httpAddr") or c.get("httpaddr") or c.get("strmHttpAddr") or "") for c in js("https://its.gwangyang.go.kr/traffic-info/cctv-list", headers=X)["data"]["result"]],
    }.items():
        try: put(src, f())
        except Exception as e: print("  kr", src, repr(e)[:160])
    return out

# ---- South Korea: Gyeonggi province traffic centre (GITS), every camera around Seoul ---------------------------------------------------
@adapter
def kr_gits():
    """List of the centre's own map: id/name/lng/lat/... joined by @. A camera is the centre's popup page, which plays its newest 30 second
    MP4 clip from gitsview.gg.go.kr; the clip address carries a long code per camera that only the page gives, hence kind p."""
    t = text("https://gits.gg.go.kr/web/map/webLoadCCTVData.do", headers={"X-Requested-With": "XMLHttpRequest"}); out = []
    for x in t.split("@"):
        m = re.fullmatch(r"\s*(\d+)/(.+)/(1\d\d\.\d+)/(3\d\.\d+)/\d+/\d+/\d+\s*", x)
        if m: out.append(row(m.group(4), m.group(3), "p", 60, "kr-gits", "KR", m.group(2), "https://gits.gg.go.kr/web/popup/webCctvPopup.do?cctvId=" + m.group(1)))
    return {"kr-gits": out}

@adapter
def tw_counties():
    """Counties whose hosts answer from abroad: Yunlin and Nantou (HLS), Pingtung, Chiayi City and Taitung (MJPEG)."""
    out = {}
    for w, s, f in (("YunlinCounty", "yunlin", lambda u: ("h", u.split("?")[0].rstrip("/") + "/index.m3u8")),
                    ("NantouCounty", "nantou", lambda u: ("h", re.sub(r"/cctv/(\w+)\.html$", r"/cctv/\1/\1.m3u8", u))),
                    ("PingtungCounty", "pingtung", lambda u: ("s~mjpeg", u if "ptits" in u else "")),
                    ("Chiayi", "chiayi", lambda u: ("s~mjpeg", u if "its.chiayi" in u else "")),
                    ("TaitungCounty", "taitung", lambda u: ("s~mjpeg", u))):
        rows = []
        for c in _tdx(w):
            k, u = f(c.get("VideoStreamURL") or "")
            if u: rows.append(row(c["PositionLat"], c["PositionLon"], k, 30, "tw-" + s, "TW", _tw_name(c), u))
        out["tw-" + s] = rows
    return out

# ---- Japan: river cameras ----------------------------------------------------------------------------------------------------------
@adapter
def jp_river():
    """MLIT "Kawa no bosai joho": 11,000 cameras of the ministry and the prefectures. The map loads one GeoJSON per prefecture. Cameras of sys_id 1 and 3
    have the picture cam/now/<id>.jpg; for sys_id 2 (the ministry's own CCTV) the picture name is only in the camera's detail file (one request each,
    about 75 minutes at one a second). About one in nine of sys_id 1 and 3 answers the "no picture" card (PNG, 30,685 bytes): verify before use."""
    F = "https://www.river.go.jp/kawabou/file/"; out = []
    for p in js(F + "files/map/pref/prefarea.json")["prefs"]:
        try: j = js(f"{F}gjson/scam/{p['prefCd']}.json")
        except RuntimeError: continue  # 101 and 4701 are answered with 404: Hokkaido is split in 102 to 105
        for f in j["features"]:
            q = f["properties"]; ln, la = f["geometry"]["coordinates"][:2]
            if q.get("pause") or not (24 < la < 46 and 122 < ln < 146): continue
            u = f"https://cam.river.go.jp/cam/now/{q['id']}.jpg"
            if q["sys_id"] == 2:
                try: u = js(f"{F}files/master/obs/scam/{q['id']}.json")["obsInfo"].get("currProvUrl")
                except (RuntimeError, KeyError): continue
            if u: out.append(row(la, ln, "s^beach_nature", 300, "mlit-river", "JP", q["name"], u))
    return {"mlit-river": out}

# ---- resolver `jsonurl`: the address answers JSON; the app takes the first .m3u8 / .mp4 address in it (h) or the last picture address (s) ----
@adapter
def txdot_live():
    """TxDOT DriveTexas camera table: HLS with an address the site renews every ten minutes for each visitor. Row url = the site's own table
    query for that one camera; the answer's data.data.httpsurl[0] is the playlist."""
    base = "https://dtx-e-cdn.maplarge.com/Api/ProcessDirect?request="
    def q(cols, where, take): return base + urllib.parse.quote(json.dumps({"action": "table/query", "query": {"sqlselect": cols, "start": 0, "table": "appgeo/cameraPoint", "take": take, "where": where}}, separators=(",", ":")))
    d = js(q(["description", "name", "httpsurl", "XY"], [], 10000))["data"]["data"]; out = []
    for nm, desc, u, xy in zip(d["name"], d["description"], d["httpsurl"], d["XY"]):
        m = re.search(r"\((-?[\d.]+) (-?[\d.]+)\)", xy or "")
        if m and ".m3u8" in (u or ""): out.append(row(m.group(2), m.group(1), "h~jsonurl", 30, "txdot-live", "US", desc or nm, q(["httpsurl"], [{"col": "name", "test": "Equal", "value": nm}], 1)))
    return {"txdot-live": out}
@adapter
def tw_wra():
    """Taiwan Water Resources Agency: a camera answers its last ten pictures (one a minute), the last one is the newest."""
    A = "https://fhyv.wra.gov.tw/FhyWeb/v1/Api/CCTV/WRA/"
    return {"tw-wra": [row(c["lat"], c["lng"], "s~jsonurl^beach_nature", 60, "tw-wra", "TW", f"{c['Name']} ({c.get('Basin_name') or c.get('Counname')})", f"{A}Cameras/{c['SourceId']}/{c['ID']}")
                       for c in js(A + "Station?$format=JSON") if c["SourceId"] != 11 and c.get("lat")]}

def main():
    if len(sys.argv) < 2 or sys.argv[1] == "list": print("\n".join(ADAPTERS)); return
    for n in (list(ADAPTERS) if sys.argv[2:] == ["all"] else sys.argv[2:]):
        try: got = ADAPTERS[n]()
        except Exception as e: print(n, "FAILED", repr(e)[:200]); continue
        for source, rows in (got if isinstance(got, dict) else {n: got}).items(): print(source, write_rows(EXTRA, source + ".americas_asia_pacific", rows), flush=True)

if __name__ == "__main__": main()
