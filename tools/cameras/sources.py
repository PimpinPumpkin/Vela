"""One adapter per source: it asks the source's own camera list and returns rows (lib.row).

  python3 sources.py list
  python3 sources.py run all            # writes extra/<source>.tsv, about 15 minutes
  python3 sources.py run NAME [NAME...]

Row kinds: s a picture, h an HLS playlist, p a web page with a live view. After a ~, how the address gives its picture: mp4 a short clip the
agency keeps replacing, mjpeg a stream of pictures, b64json JSON with the picture in it, jsonpick a listing that names the picture's
current address (`LISTING#id=<camera id>`). After a ^, what the view shows when it is not a road: city_street, beach_nature, airport, rail, other.
"""
import json, os, re, sys, urllib.parse, xml.etree.ElementTree as ET
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from lib import get, getjson, row, write_rows, arcgis_features, geojson_points, clean

HERE = os.path.dirname(os.path.abspath(__file__))
EXTRA = os.path.join(HERE, "extra")
CACHE = os.path.join(HERE, "cache"); os.makedirs(CACHE, exist_ok=True)
import time
def fresh(path, max_age=86400): return os.path.exists(path) and time.time() - os.path.getmtime(path) < max_age
ADAPTERS = {}
def adapter(f): ADAPTERS[f.__name__] = f; return f

@adapter
def quebec511():
    j = getjson("https://ws.mapserver.transports.gouv.qc.ca/swtq?service=wfs&version=2.0.0&request=getfeature&typename=ms:infos_cameras&outputformat=geojson&srsname=EPSG:4326")
    out = []
    for p, la, ln in geojson_points(j):
        out.append(row(la, ln, "s~mp4", 60, "quebec511", "CA", p.get("DescriptionLocalisationEn") or p.get("DescriptionLocalisationFr"),
                       f"https://www.quebec511.info/Carte/Fenetres/camera.ashx?id={p['IDEcamera']}&format=mp4"))
    return out

@adapter
def sg_lta():
    api = "https://api.data.gov.sg/v1/transport/traffic-images"
    j = getjson(api)
    out = []
    for c in j["items"][0]["cameras"]:
        out.append(row(c["location"]["latitude"], c["location"]["longitude"], "s~jsonpick", 20, "sg-datagov", "SG", f"Singapore camera {c['camera_id']}", f"{api}#id={c['camera_id']}"))
    return out

@adapter
def catalonia_sct():
    st, ct, b, _ = get("http://www.gencat.cat/transit/opendata/cameres.xml")
    t = b.decode("utf-8", "replace")
    out = []
    for m in re.finditer(r"<cite:cameres .*?</cite:cameres>", t, re.S):
        s = m.group(0)
        def g(tag):
            x = re.search(rf"<cite:{tag}>(.*?)</cite:{tag}>", s, re.S); return x.group(1).strip() if x else ""
        co = re.search(r">\s*(-?[\d.]+),(-?[\d.]+)\s*</gml:coordinates>", s)
        if not co or not g("link"): continue
        out.append(row(co.group(2), co.group(1), "s", 300, "sct-catalunya", "ES", f"{g('carretera')} {g('pk')} {g('municipi')}".strip(), g("link")))
    return out

@adapter
def euskadi():
    st, ct, b, _ = get("https://opendata.euskadi.eus/contenidos/ds_localizaciones/camaras_trafico/opendata/camaras-trafico.json")
    t = b.decode("utf-8", "replace"); t = t[t.index("["): t.rindex("]") + 1]
    return [row(c["LATWGS84"], c["LONWGS84"], "s", 180, "trafikoa", "ES", f"{c.get('ROAD','')} {c.get('TITLE','')}", c["URLCAM"]) for c in json.loads(t) if c.get("URLCAM")]

@adapter
def vigo():
    j = getjson("https://datos.vigo.org/data/trafico/camaras-trafico.geojson")
    return [row(la, ln, "s", 60, "vigo", "ES", p.get("nombre"), p["url"]) for p, la, ln in geojson_points(j) if p.get("url")]

@adapter
def malaga():
    j = getjson("https://datosabiertos.malaga.eu/recursos/transporte/trafico/da_camarasTrafico-4326.geojson")
    return [row(la, ln, "s", 60, "malaga", "ES", p.get("DESCRIPCION") or p.get("NOMBRE"), p["URLIMAGEN"]) for p, la, ln in geojson_points(j) if p.get("URLIMAGEN")]

TX_DISTRICTS = "ABL AMA ATL AUS BMT BRY BWD CHS CRP DAL ELP FTW HOU LBB LFK LRD ODA PAR PHR SAT SJT TYL WAC WFS YKM".split()
@adapter
def txdot():
    """TxDOT ITS (its.txdot.gov). Snapshot = JSON {"snippet": base64 JPEG}: resolver kind b64json."""
    out = []
    for d in TX_DISTRICTS:
        try: j = getjson(f"https://its.txdot.gov/its/DistrictIts/GetCctvStatusListByDistrict?districtCode={d}")
        except RuntimeError as e: print("  txdot", d, "failed"); continue
        for road, cams in j.get("roadwayCctvStatuses", {}).items():
            for c in cams:
                if not c.get("hasSnapshot") or "Online" not in (c.get("statusDescription") or ""): continue
                if not c.get("latitude") or not c.get("longitude"): continue
                out.append(row(c["latitude"], c["longitude"], "s~b64json", 60, "txdot", "US", c.get("name") or c["icd_Id"],
                               "https://its.txdot.gov/its/DistrictIts/GetCctvSnapshotByIcdId?icdId=" + urllib.parse.quote(c["icd_Id"]) + "&districtCode=" + d))
    return out


@adapter
def deldot():
    j = getjson("https://tmc.deldot.gov/json/videocamera.json")
    return [row(c["lat"], c["lon"], "h", 30, "deldot", "US", c.get("title"), c["urls"]["m3u8s"]) for c in j["videoCameras"]
            if c.get("enabled") and c.get("status") != "Unavailable" and c.get("urls", {}).get("m3u8s")]

@adapter
def modot():
    j = getjson("https://traveler.modot.org/timconfig/feed/desktop/StreamingCams2.json")
    return [row(c["y"], c["x"], "h", 30, "modot", "US", c.get("location"), c["html"]) for c in j if str(c.get("html", "")).endswith(".m3u8")]

@adapter
def iteris_atis():
    """Iteris ATIS camera layer (needs the state site as Referer): Montana and South Dakota."""
    out = []
    for st, ref, name in (("mt", "https://www.511mt.net/", "mt511"), ("sd", "https://sd511.org/", "sd511")):
        s, ct, b, _ = get(f"https://{st}.cdn.iteris-atis.com/geojson/icons/metadata/icons.cameras.geojson", headers={"Referer": ref})
        if s != 200: print("  iteris", st, s); continue
        for f in json.loads(b)["features"]:
            lng, lat = f["geometry"]["coordinates"][:2]
            for c in f["properties"].get("cameras", [])[:1]:
                if c.get("image"): out.append(row(lat, lng, "s", 300, name, "US", c.get("description") or f["properties"].get("description"), c["image"]))
    return out


@adapter
def kytc():
    """Kentucky Transportation Cabinet (GoKY) ArcGIS layer."""
    fs = arcgis_features("https://services2.arcgis.com/CcI36Pduqd0OR4W9/ArcGIS/rest/services/trafficCamerasCur_Prd/FeatureServer/0", geometry=False)
    return [row(a["latitude"], a["longitude"], "s", 60, "kytc", "US", a.get("description") or a.get("name"), a["snapshot"])
            for a, g in fs if a.get("snapshot") and a.get("latitude") and (a.get("status") or "").lower() in ("", "online", "active", "ok")]

@adapter
def lexington_ky():
    fs = arcgis_features("https://services1.arcgis.com/Mg7DLdfYcSWIaDnu/ArcGIS/rest/services/Traffic_Camera_Locations_Public_view/FeatureServer/0", fields="location,still_url")
    return [row(g["y"], g["x"], "s", 30, "lexington-ky", "US", a.get("location"), a["still_url"]) for a, g in fs if a.get("still_url") and g.get("x")]


@adapter
def nzta():
    j = getjson("https://trafficnz.info/service/traffic/rest/4/cameras/all", headers={"Accept": "application/json"})
    return [row(c["latitude"], c["longitude"], "s", 300, "nzta", "NZ", c.get("name"), "https://www.trafficnz.info" + c["imageUrl"])
            for c in j["response"]["camera"] if not c.get("offline") and not c.get("underMaintenance") and c.get("imageUrl") and c.get("latitude")]


@adapter
def caltrans():
    """Caltrans CWWP2: 12 district files; live HLS where the camera streams, else the current still."""
    out = []
    for d in range(1, 13):
        try: j = getjson(f"https://cwwp2.dot.ca.gov/data/d{d}/cctv/cctvStatusD{d:02d}.json")
        except RuntimeError: print("  caltrans district", d, "failed"); continue
        for e in j.get("data", []):
            c = e.get("cctv", {}); loc = c.get("location", {}); im = c.get("imageData", {})
            if c.get("inService") != "true": continue
            try: la, ln = float(loc["latitude"]), float(loc["longitude"])
            except (KeyError, ValueError): continue
            name = loc.get("locationName") or loc.get("route")
            hls = im.get("streamingVideoURL") or ""
            still = (im.get("static") or {}).get("currentImageURL") or ""
            if hls.endswith(".m3u8"): out.append(row(la, ln, "h", 30, "caltrans", "US", name, hls))
            elif still: out.append(row(la, ln, "s", 60, "caltrans", "US", name, still))
    return out


@adapter
def carsprogram():
    """Castle Rock CARS-511 public map-features feed (Colorado, Minnesota); WMP views are HLS playlists."""
    out = []
    for st, src in (("co", "cars-co"), ("mn", "cars-mn")):
        j = getjson(f"https://api-511x-{st}.carsprogram.org/cameras/map-features")
        for f in j.get("features", []):
            p = f["properties"]; lng, lat = f["geometry"]["coordinates"][:2]
            views = [v for v in p.get("views", []) if not v.get("broken") and v.get("url")]
            hls = [v for v in views if v.get("type") == "WMP" and v["url"].endswith(".m3u8")]
            img = [v for v in views if v.get("type") == "STILL_IMAGE"]
            if hls: out.append(row(lat, lng, "h", 30, src, "US", p.get("name") or p.get("route"), hls[0]["url"]))
            elif img: out.append(row(lat, lng, "s", 60, src, "US", p.get("name") or p.get("route"), img[0]["url"]))
    return out


@adapter
def nddot():
    fs = arcgis_features("https://gis.dot.nd.gov/ArcGIS/rest/services/external/rcrs_dynamic/MapServer/5", fields="Description,Link,Active")
    return [row(g["y"], g["x"], "s", 300, "nddot", "US", a.get("Description"), a["Link"]) for a, g in fs if a.get("Active") == "Y" and a.get("Link") and g.get("x")]


@adapter
def nsw_livetraffic():
    j = getjson("https://data.livetraffic.com/cameras/traffic-cam.json")
    return [row(la, ln, "s", 60, "nsw-livetraffic", "AU", f"{p.get('title','')} {p.get('direction','')}".strip(), p["href"]) for p, la, ln in geojson_points(j) if p.get("href")]

# ---- shared platform: the "ibi511" vendor site (List/GetData/Cameras), anonymous, used by many agencies -------------------
IBI511 = {  # source name -> (host, country)
    "az511": ("az511.gov", "US"), "la511": ("511la.org", "US"), "ak511": ("511.alaska.gov", "US"), "pa511": ("www.511pa.com", "US"),
    "ga511": ("511ga.org", "US"), "fl511": ("fl511.com", "US"), "wi511": ("www.511wi.gov", "US"), "id511": ("511.idaho.gov", "US"),
    "nvroads": ("nvroads.com", "US"), "udot": ("udottraffic.utah.gov", "US"), "drivenc": ("drivenc.gov", "US"),
    "ne511": ("newengland511.org", "US"), "ctroads": ("www.ctroads.org", "US"),
    # Canadian provincial 511 portals (same IBI511 DataTables endpoint, anonymous)
    "ab511": ("511.alberta.ca", "CA"), "on511": ("511on.ca", "CA"), "mb511": ("www.manitoba511.ca", "CA"),
    "nb511": ("511.gnb.ca", "CA"), "nl511": ("511nl.ca", "CA"), "sk511": ("hotline.gov.sk.ca", "CA"),
    "ns511": ("511.novascotia.ca", "CA"), "yt511": ("511yukon.ca", "CA"),
}
def ibi511(host, cc, source, page=100):
    out = []; seen = set()
    def fetch(start, length):
        q = json.dumps({"columns": [{"data": None, "name": ""}, {"name": "sortId", "s": True}], "order": [{"column": 1, "dir": "asc"}],
                        "start": start, "length": length, "search": {"value": ""}})
        return getjson(f"https://{host}/List/GetData/Cameras?query=" + urllib.parse.quote(q) + "&lang=en-US")
    def take(data):
        for c in data:
            if c.get("id") in seen: continue
            seen.add(c.get("id"))
            m = re.search(r"POINT \((-?[\d.]+) (-?[\d.]+)\)", ((c.get("latLng") or {}).get("geography") or {}).get("wellKnownText", ""))
            if not m: continue
            for im in c.get("images", [])[:1]:
                if im.get("disabled") or im.get("blocked") or not im.get("imageUrl"): continue
                out.append(row(m.group(2), m.group(1), "s", 60, source, cc, (im.get("description") or "").replace("N/A", "") or c.get("location"), "https://" + host + im["imageUrl"]))
    total = fetch(0, 1).get("recordsTotal", 0)
    start = 0
    while start < total:
        try:
            take(fetch(start, page)["data"])
        except RuntimeError:  # the server sometimes 500s on a big page: retry it in small pieces
            for s2 in range(start, min(start + page, total), 25):
                try: take(fetch(s2, 25)["data"])
                except RuntimeError: print("  gap at", s2)
        start += page
    return out
for _n, (_h, _cc) in IBI511.items():
    ADAPTERS[_n] = (lambda h=_h, cc=_cc, n=_n: ibi511(h, cc, n))

# ---- more agencies: Canada, the United States, Europe, Asia and the Pacific ----
import math as _math

def _merc_to_wgs84(x, y):
    lng = float(x) * 180.0 / 20037508.342789244
    lat = _math.degrees(2.0 * _math.atan(_math.exp(float(y) * _math.pi / 20037508.342789244)) - _math.pi / 2.0)
    return lat, lng

@adapter
def calgary_open():
    """City of Calgary open data traffic cameras (Socrata, direct JPEGs)."""
    out = []
    for c in getjson("https://data.calgary.ca/resource/k7p9-kppz.json?$limit=1000"):
        u = (c.get("camera_url") or {}).get("url")
        co = (c.get("point") or {}).get("coordinates") or []
        if not u or len(co) < 2: continue
        if u.startswith("http://"): u = "https://" + u[7:]
        out.append(row(co[1], co[0], "s", 60, "calgary-open", "CA", c.get("camera_location") or (c.get("camera_url") or {}).get("description"), u))
    return out

@adapter
def drivebc():
    """DriveBC official public webcams API."""
    j = getjson("https://www.drivebc.ca/api/webcams/?format=json")
    out = []
    for c in j:
        if c.get("marked_stale") or not c.get("is_on", True): continue
        loc = (c.get("location") or {}).get("coordinates") or []
        img = (c.get("links") or {}).get("imageDisplay") or ""
        if len(loc) < 2 or not img: continue
        url = img if img.startswith("http") else "https://www.drivebc.ca" + img.split("?")[0]
        nm = f"{c.get('name', '')} {c.get('orientation', '')}".strip() or c.get("caption")
        out.append(row(loc[1], loc[0], "s", 300, "drivebc", "CA", nm, url))
    return out

@adapter
def toronto_rescu():
    """City of Toronto RESCU traffic cameras JSON."""
    st, ct, b, _ = get("https://opendata.toronto.ca/transportation/tmc/rescucameraimages/Data/tmcearthcameras.json")
    t = b.decode("utf-8", "replace")
    j = json.loads(t[t.index("{"): t.rindex("}") + 1])
    out = []
    for c in j.get("Data", []):
        num = str(c.get("Number") or "").strip()
        if not num or not c.get("Latitude") or not c.get("Longitude"): continue
        url = f"https://opendata.toronto.ca/transportation/tmc/rescucameraimages/CameraImages/loc{num}.jpg"
        out.append(row(c["Latitude"], c["Longitude"], "s", 60, "toronto-rescu", "CA", c.get("Name") or f"Toronto {num}", url))
    return out

@adapter
def austin_tx():
    """City of Austin Open Data roadway traffic cameras (Socrata, direct JPEGs)."""
    j = getjson("https://data.austintexas.gov/resource/b4k4-adkb.json?$limit=2000")
    out = []
    for c in j:
        if (c.get("camera_status") or "").upper() not in ("", "TURNED_ON", "ACTIVE", "ONLINE"): continue
        u = c.get("screenshot_address")
        co = (c.get("location") or {}).get("coordinates") or []
        if not u or len(co) < 2: continue
        out.append(row(co[1], co[0], "s", 60, "austin-tx", "US", c.get("location_name") or c.get("camera_id"), u))
    return out

@adapter
def algo_al():
    """Alabama ALGO Traffic API: public snapshot JPEGs (Wowza HLS is US-geoblocked 403 outside the US)."""
    j = getjson("https://api.algotraffic.com/v4.0/Cameras")
    out = []
    for c in j:
        loc = c.get("location") or {}
        la, ln = loc.get("latitude"), loc.get("longitude")
        if la is None or ln is None: continue
        rt = loc.get("displayRouteDesignator") or ""
        xs = loc.get("displayCrossStreet") or ""
        dr = loc.get("direction") or ""
        nm = " ".join(x for x in (rt, "at" if rt and xs else "", xs, dr) if x).strip() or f"ALGO {c.get('id')}"
        snap = c.get("snapshotImageUrl") or ""
        if snap: out.append(row(la, ln, "s", 60, "algo-al", "US", nm, snap))
    return out

@adapter
def md_chart():
    """Maryland SHA CHART live HLS streams."""
    j = getjson("https://chartexp1.sha.maryland.gov/CHARTExportClientService/getCameraMapDataJSON.do")
    out = []
    for c in j.get("data", []):
        if c.get("commMode") != "ONLINE" or c.get("opStatus") != "OK": continue
        la, ln, ip, cid = c.get("lat"), c.get("lon"), c.get("cctvIp"), c.get("id")
        if not la or not ln or not ip or not cid: continue
        out.append(row(la, ln, "h", 30, "md-chart", "US", c.get("description") or c.get("name"), f"https://{ip}/rtplive/{cid}/playlist.m3u8"))
    return out

@adapter
def iowa_dot():
    """Iowa DOT ArcGIS Traffic_Cameras_View: live HLS with snapshot fallback."""
    fs = arcgis_features("https://services.arcgis.com/8lRhdTsQyJpO52F1/ArcGIS/rest/services/Traffic_Cameras_View/FeatureServer/0")
    out = []
    for a, g in fs:
        la = a.get("latitude") or g.get("y"); ln = a.get("longitude") or g.get("x")
        if not la or not ln: continue
        nm = a.get("Desc_") or a.get("ImageName") or a.get("COMMON_ID")
        hls = (a.get("VideoURL") or "").strip()
        img = (a.get("ImageURL") or "").strip()
        if hls.endswith(".m3u8"): out.append(row(la, ln, "h", 30, "iowa-dot", "US", nm, hls))
        elif img.startswith("http"): out.append(row(la, ln, "s", 60, "iowa-dot", "US", nm, img))
    return out

@adapter
def travelmidwest():
    """Illinois / Midwest TravelMidwest camera GeoJSON."""
    j = getjson("https://www.travelmidwest.com/lmiga/cameras.json")
    out = []
    for p, la, ln in geojson_points(j):
        vid = (p.get("videoUrl") or "").strip()
        nm = p.get("description") or p.get("onRoad") or p.get("id")
        if vid.endswith(".m3u8"):
            out.append(row(la, ln, "h", 30, "travelmidwest", "US", nm, vid))
            continue
        urls = p.get("urls") or []
        u = (urls[0].get("url") or urls[0].get("thumbnail")) if urls else ""
        if u and u.startswith("http"):
            out.append(row(la, ln, "s", 60, "travelmidwest", "US", nm, u))
    return out

@adapter
def il_dot():
    """Illinois GettingAroundIllinois ArcGIS public traffic cameras."""
    fs = arcgis_features("https://services2.arcgis.com/aIrBD8yn1TDTEXoz/ArcGIS/rest/services/TrafficCamerasTM_Public/FeatureServer/0")
    out = []
    for a, g in fs:
        if str(a.get("TooOld") or "").lower() == "true": continue
        la = a.get("y") or g.get("y"); ln = a.get("x") or g.get("x")
        u = (a.get("SnapShot") or "").strip()
        if not la or not ln or not u.startswith("http"): continue
        nm = f"{a.get('CameraLocation','')} {a.get('CameraDirection','')}".strip()
        out.append(row(la, ln, "s", 60, "il-dot", "US", nm, u))
    return out

@adapter
def mi_midrive():
    """Michigan DOT MiDrive camera list."""
    j = getjson("https://mdotjboss.state.mi.us/MiDrive/camera/list")
    out = []
    for c in j:
        cm = re.search(r"lat=(-?[\d.]+)&lon=(-?[\d.]+)", c.get("county") or "")
        im = re.search(r'src="(https?://[^"]+)"', c.get("image") or "")
        if not cm or not im: continue
        nm = f"{c.get('route','')} {c.get('location','')}".strip()
        out.append(row(cm.group(1), cm.group(2), "s", 60, "mi-midrive", "US", nm, im.group(1)))
    return out

@adapter
def nmroads():
    """New Mexico DOT NMRoads cameras."""
    j = getjson("https://servicev4.nmroads.com/RealMapWAR/GetCameraInfo")
    out = []
    for c in j.get("cameraInfo", []):
        if not c.get("enabled") or not c.get("snapshotFile") or not c.get("lat") or not c.get("lon"): continue
        out.append(row(c["lat"], c["lon"], "s", 60, "nmroads", "US", c.get("title") or c.get("name"), c["snapshotFile"]))
    return out

@adapter
def wsdot():
    """Washington State DOT Traveler Cameras JSON (WebMercator -> WGS84)."""
    j = getjson("https://data.wsdot.wa.gov/travelcenter/Cameras.json")
    out = []
    for f in j.get("features", []):
        a = f.get("attributes") or {}; g = f.get("geometry") or {}
        u = (a.get("ImageURL") or "").strip()
        if not u.startswith("http") or g.get("x") is None or g.get("y") is None: continue
        la, ln = _merc_to_wgs84(g["x"], g["y"])
        out.append(row(la, ln, "s", 120, "wsdot", "US", a.get("CameraTitle") or f"WSDOT {a.get('CameraID')}", u))
    return out

@adapter
def tripcheck():
    """Oregon DOT TripCheck CCTV inventory."""
    st, ct, b, _ = get("https://www.tripcheck.com/Scripts/map/data/cctvinventory.js")
    j = json.loads(b.decode("utf-8", "replace"))
    out = []
    for f in j.get("features", []):
        a = f.get("attributes") or {}
        fn = (a.get("filename") or "").strip()
        la, ln = a.get("latitude"), a.get("longitude")
        if not fn or la is None or ln is None: continue
        u = fn if fn.startswith("http") else "https://www.tripcheck.com/RoadCams/cams/" + urllib.parse.quote(fn)
        out.append(row(la, ln, "s", 120, "tripcheck", "US", a.get("title") or a.get("route"), u))
    return out

@adapter
def seattle_sdot():
    """City of Seattle SDOT traveler cameras."""
    j = getjson("https://web.seattle.gov/Travelers/api/Map/Data?zoomId=13&type=2")
    out = []
    for f in j.get("Features", []):
        pt = f.get("PointCoordinate") or []
        if len(pt) < 2: continue
        for c in f.get("Cameras", []):
            im = (c.get("ImageUrl") or "").strip()
            if not im: continue
            if im.startswith("http"): u = im
            elif c.get("Type") == "wsdot": u = "https://images.wsdot.wa.gov/nw/" + im
            else: u = "https://www.seattle.gov/trafficcams/images/" + im
            out.append(row(pt[0], pt[1], "s", 60, "seattle-sdot", "US", c.get("Description") or c.get("Id"), u))
    return out

@adapter
def uk_tfl():
    """Transport for London JamCams: the still, newer than the clip beside it."""
    j = getjson("https://api.tfl.gov.uk/Place/Type/JamCam")
    out = []
    for p in j:
        props = {a["key"]: a["value"] for a in p.get("additionalProperties", [])}
        if props.get("available") == "false": continue
        la, ln = p.get("lat"), p.get("lon")
        if la is None or ln is None: continue
        img = props.get("imageUrl") or ""
        nm = f"{p.get('commonName','')} {props.get('view','')}".strip()
        if img: out.append(row(la, ln, "s", 60, "tfl-jamcam", "GB", nm, img))
    return out

@adapter
def it_autostrade():
    """Italy Autostrade per l'Italia motorway webcams."""
    j = getjson("https://viabilita.autostrade.it/json/webcams.json")
    out = []
    for c in j.get("webcams", []):
        la, ln = c.get("n_crd_lat"), c.get("n_crd_lon")
        f0 = ((c.get("frames") or {}).get("F_0") or {}).get("t_url") or ""
        if not la or not ln or not f0: continue
        u = f0 if f0.startswith("http") else "https://video.autostrade.it/video-frames/" + f0.lstrip("/")
        out.append(row(la, ln, "s", 300, "autostrade", "IT", c.get("t_des_pub") or c.get("t_des") or c.get("c_str"), u))
    return out

@adapter
def fi_digitraffic():
    """Finland Fintraffic Digitraffic weathercam stations & active presets."""
    j = getjson("https://tie.digitraffic.fi/api/weathercam/v1/stations", headers={"Digitraffic-User": "VelaMaps/1.0", "Accept-Encoding": "gzip"})
    out = []
    for f in j.get("features", []):
        co = (f.get("geometry") or {}).get("coordinates") or []
        p = f.get("properties") or {}
        if len(co) < 2 or p.get("collectionStatus") != "GATHERING": continue
        base_nm = p.get("name") or p.get("id") or ""
        for pr in p.get("presets") or []:
            if not pr.get("inCollection") or not pr.get("id"): continue
            pid = pr["id"]
            out.append(row(co[1], co[0], "s", 600, "digitraffic", "FI", f"{base_nm} - {pid}", f"https://weathercam.digitraffic.fi/{pid}.jpg"))
    return out

@adapter
def is_vegagerdin():
    """Iceland Vegagerdin Ring Road webcams."""
    j = getjson("https://gagnaveita.vegagerdin.is/api/vefmyndavelar2014_1")
    out = []
    for c in j:
        u = (c.get("Slod") or "").strip()
        la, ln = c.get("Breidd"), c.get("Lengd")
        if not u.startswith("http") or not la or not ln: continue
        nm = f"{c.get('Myndavel','')} {c.get('Skyring','')}".strip()
        out.append(row(la, ln, "s", 300, "vegagerdin", "IS", nm, u))
    return out

@adapter
def hk_td():
    """Hong Kong Transport Department traffic snapshot cameras."""
    st, ct, b, _ = get("https://static.data.gov.hk/td/traffic-snapshot-images/code/Traffic_Camera_Locations_En.xml")
    root = ET.fromstring(b)
    out = []
    for im in root.iter("image"):
        la = im.findtext("latitude"); ln = im.findtext("longitude"); u = (im.findtext("url") or "").strip()
        if not la or not ln or not u.startswith("http"): continue
        out.append(row(la, ln, "s", 120, "hk-td", "HK", im.findtext("description") or im.findtext("key"), u))
    return out

@adapter
def es_dgt():
    """Spain DGT DATEX II v3.7 national road cameras."""
    st, ct, b, _ = get("https://nap.dgt.es/datex2/v3/dgt/DevicePublication/camaras_datex2_v37.xml")
    t = b.decode("utf-8", "replace")
    out = []
    for m in re.finditer(r"<[^:>]*:device\b.*?</[^:>]*:device>", t, re.S):
        blk = m.group(0)
        la = re.search(r"<[^:>]*:latitude>(-?[\d.]+)</", blk)
        ln = re.search(r"<[^:>]*:longitude>(-?[\d.]+)</", blk)
        u = re.search(r"<[^:>]*:deviceUrl>(https?://[^<]+)</", blk)
        if not (la and ln and u): continue
        rd = re.search(r"<[^:>]*:roadNumber>([^<]+)</", blk)
        km = re.search(r"<[^:>]*:kilometerPoint>([^<]+)</", blk)
        nm = f"{rd.group(1) if rd else 'DGT'} km {km.group(1)}".strip() if km else (rd.group(1) if rd else "DGT Spain")
        out.append(row(la.group(1), ln.group(1), "s", 300, "dgt-es", "ES", nm, u.group(1).strip()))
    return out

@adapter
def es_madrid():
    """City of Madrid traffic cameras KML."""
    st, ct, b, _ = get("https://datos.madrid.es/egob/catalogo/202088-0-trafico-camaras.kml")
    t = b.decode("utf-8", "replace")
    out = []
    for m in re.finditer(r"<Placemark>.*?</Placemark>", t, re.S):
        blk = m.group(0)
        co = re.search(r"<coordinates>\s*(-?[\d.]+),(-?[\d.]+)", blk)
        u = re.search(r'src=(https?://[^\s"\'<>]+\.jpg)', blk, re.I)
        if not (co and u): continue
        nm = re.search(r'<Data name="Nombre"><value>([^<]+)</value>', blk)
        out.append(row(co.group(2), co.group(1), "s", 180, "madrid-city", "ES", nm.group(1) if nm else "Madrid", u.group(1)))
    return out

# ---- lists made by others: the views are public, the addresses are the operators' own ----

# offices whose streams answered 403 or nothing on 2026-12-01
LES_SKIP = {"atcs-denpasar", "cctv-salatiga"}

@adapter
def les():
    """Live-Environment-Streams (William Ricchiuti, CC BY 4.0): live streams of road and city offices, with the offices' own addresses."""
    p = os.path.join(CACHE, "les_streams.geojson")
    if not fresh(p):
        st, ct, b, _ = get("https://raw.githubusercontent.com/william-ricchiuti/Live-Environment-Streams/main/streams.geojson", maxbytes=100_000_000)
        open(p, "wb").write(b)
    j = json.load(open(p, encoding="utf-8"))
    out = []
    for f in j["features"]:
        pr = f["properties"]
        if pr.get("status") != "active" or pr.get("coordinates_quality") != "exact": continue
        if pr.get("source_family") in LES_SKIP: continue
        lng, lat = f["geometry"]["coordinates"][:2]
        kind = {"hls": "h", "mjpeg": "s~mjpeg", "mp4": "s~mp4"}.get(pr["url_type"])
        if not kind: continue
        out.append(row(lat, lng, kind, 30, ("les-" + pr["source_family"])[:20], pr["country_code"], re.sub(r"^[A-Za-z ]+ - ", "", pr["name"]), pr["url"]))
    return out

WW_CATEGORY = [("airport", "airport"), ("railway", "rail"), ("beach", "beach_nature"), ("surf", "beach_nature"), ("nature", "beach_nature"),
               ("birds", "beach_nature"), ("volcano", "beach_nature"), ("ski resort", "beach_nature"), ("urban", "city_street")]
CC_ALIAS = {"USA": "US", "UK": "GB", "United Kingdom": "GB", "Russia": "RU", "South Korea": "KR", "Czech Republic": "CZ", "Czechia": "CZ",
            "Turkey": "TR", "Vietnam": "VN", "Taiwan": "TW", "Iran": "IR", "Macedonia": "MK", "Moldova": "MD", "Bolivia": "BO", "Venezuela": "VE",
            "Tanzania": "TZ", "Syria": "SY", "Laos": "LA", "Brunei": "BN", "Cape Verde": "CV", "Ivory Coast": "CI", "Kosovo": "XK", "Netherlands": "NL", "Curaçao": "CW", "DR Congo": "CD", "UAE": "AE", "U.S. VIrgin Islands": "VI"}
@adapter
def worldwatcher():
    """worldwatcher.live: public live views of cities, beaches, airports and railways. A row is the view's page (kind p); the page names a
    YouTube broadcast, which the app plays."""
    p = os.path.join(CACHE, "worldwatcher_cameras.json")
    if fresh(p): j = json.load(open(p, encoding="utf-8"))
    else:
        j = getjson("https://worldwatcher.live/api/cameras"); json.dump(j, open(p, "w", encoding="utf-8"))
    names = dict(l.split(chr(9)) for l in open(os.path.join(HERE, "countries.tsv"), encoding="utf-8").read().split(chr(10)) if l)
    by_name = {v: k for k, v in names.items()}
    out = []
    for c in j:
        la, ln = c["coords"][0], c["coords"][1]
        cat = next((v for t, v in WW_CATEGORY if t in c.get("tags", [])), "other")
        cn = (c.get("country") or "").strip()
        cc = CC_ALIAS.get(cn, by_name.get(cn, ""))
        out.append(row(la, ln, "p^" + cat, 60, "worldwatcher", cc or "ZZ", f"{c['name']}, {c.get('location','')}".strip(", "), "https://worldwatcher.live/" + c["public_id"]))
    return out

@adapter
def it_southtyrol():
    """South Tyrol, Open Data Hub: mountain and ski views, the ones with a picture of their own."""
    out = []
    page = 1
    while page <= 12:
        j = getjson(f"https://tourism.api.opendatahub.com/v1/WebcamInfo?pagesize=200&pagenumber={page}&active=true")
        items = j.get("Items") or []
        if not items: break
        for it in items:
            gps = (it.get("GpsInfo") or [{}])[0]
            la, ln = gps.get("Latitude"), gps.get("Longitude")
            if not la or not ln: continue
            cand = (it.get("Webcamurl") or "").strip()
            if not re.search(r"\.(?:jpe?g|png)(?:\?|$)", cand, re.I):
                cand = (it.get("Previewurl") or "").strip()
            if not cand.startswith("http") or not re.search(r"\.(?:jpe?g|png)(?:\?|$)", cand, re.I): continue
            det = it.get("Detail") or {}
            nm = (det.get("en") or det.get("de") or det.get("it") or {}).get("Title") or it.get("Id")
            out.append(row(la, ln, "s^beach_nature", 300, "southtyrol-odh", "IT", nm, cand))
        if page >= int(j.get("TotalPages") or 1): break
        page += 1
    return out

@adapter
def alltrafficcams_borders():
    """Border crossings in south-east Europe: alltrafficcams.com names the operators' own streams and pictures."""
    st, _, b, _ = get("https://alltrafficcams.com/world-border-crossings-cameras.html")
    pages = sorted(set(re.findall(r'href=["\'](https?://alltrafficcams\.com/live/border-crossings/[^"\']+)["\']', b.decode("utf-8", "replace"))))
    cc_map = {"serbia": "RS", "croatia": "HR", "hungary": "HU", "bosnia-herzegovina": "BA", "montenegro": "ME",
              "albania": "AL", "bulgaria": "BG", "greece": "GR", "north-macedonia": "MK", "kosovo": "XK",
              "poland": "PL", "ukraine": "UA", "romania": "RO", "slovenia": "SI", "austria": "AT", "germany": "DE"}
    out = []; seen = set()
    for pu in pages:
        s, _, pb, _ = get(pu)
        if s != 200: continue
        t = pb.decode("utf-8", "replace")
        # Coordinates from embedded map iframe (!2dLNG!3dLAT or !3dLAT!4dLNG)
        lat = lng = None
        for m in re.finditer(r"!2d(-?\d+\.\d+)!3d(-?\d+\.\d+)", t):
            ln, la = float(m.group(1)), float(m.group(2))
            if 34 <= la <= 60 and 5 <= ln <= 35: lat, lng = la, ln; break
        if lat is None:
            for m in re.finditer(r"!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)", t):
                la, ln = float(m.group(1)), float(m.group(2))
                if 34 <= la <= 60 and 5 <= ln <= 35: lat, lng = la, ln; break
        if lat is None: continue
        slug = pu.rstrip("/").split("/live/border-crossings/")[-1]
        parts = slug.split("/")
        cc = cc_map.get(parts[0], "EU")
        title = " - ".join(x.replace("-", " ").title() for x in parts[-1:])
        m3u8s = sorted(set(re.findall(r'https?://[^\s"\'<>]+\.m3u8[^\s"\'<>]*', t)))
        jpgs = sorted(set(u for u in re.findall(r'https?://[^\s"\'<>]+\.(?:jpg|jpeg)', t, re.I)
                          if "alltrafficcams.com" not in u and ("hak.hr" in u or "kamere" in u or "cam" in u or "border" in u)))
        idx = 0
        for u in m3u8s:
            if u in seen: continue
            seen.add(u); idx += 1
            out.append(row(lat + idx * 0.00005, lng, "h", 30, "atc-borders", cc, f"{title} ({idx})", u))
        for u in jpgs:
            if u in seen: continue
            seen.add(u); idx += 1
            out.append(row(lat + idx * 0.00005, lng, "s", 60, "atc-borders", cc, f"{title} ({idx})", u))
    return out

if __name__ == "__main__":
    if len(sys.argv) < 2 or sys.argv[1] == "list": print("\n".join(ADAPTERS)); sys.exit()
    names = list(ADAPTERS) if sys.argv[2:] == ["all"] else sys.argv[2:]
    for n in names:
        try:
            r = ADAPTERS[n](); print(n, write_rows(EXTRA, n, r))
        except Exception as e:
            print(n, "FAILED", repr(e)[:200])
