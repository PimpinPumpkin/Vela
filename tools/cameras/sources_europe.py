"""More adapters, for Europe and South Africa: the same rows as sources.py.

  python3 sources_europe.py list
  python3 sources_europe.py run NAME [NAME...]     # writes extra/NAME.europe.tsv
  python3 sources_europe.py run all

Every source answers without a key, a login or a cookie. An adapter writes every camera its operator lists; verify.py then says which work.
"""
import collections, json, os, re, sys, urllib.parse
from lib import clean, geojson_points, get, getjson, row, write_rows

HERE = os.path.dirname(os.path.abspath(__file__))
EXTRA = os.path.join(HERE, "extra")
ADAPTERS = {}
def adapter(f): ADAPTERS[f.__name__] = f; return f

def text(url, enc="utf-8", **kw):
    st, ct, b, _ = get(url, **kw)
    if st != 200: raise RuntimeError(f"{url} -> {st} {b[:120]!r}")
    return b.decode(enc, "replace")

def utm_to_wgs84(x, y, zone, north=True):
    """WGS84 / ETRS89 UTM metres to degrees (series good to under a metre inside the zone)."""
    import math
    a = 6378137.0; f = 1 / 298.257223563; k0 = 0.9996
    e2 = f * (2 - f); ep = e2 / (1 - e2); e1 = (1 - math.sqrt(1 - e2)) / (1 + math.sqrt(1 - e2))
    m = (y if north else y - 1e7) / k0
    mu = m / (a * (1 - e2 / 4 - 3 * e2 ** 2 / 64 - 5 * e2 ** 3 / 256))
    p = mu + (3 * e1 / 2 - 27 * e1 ** 3 / 32) * math.sin(2 * mu) + (21 * e1 ** 2 / 16) * math.sin(4 * mu) + (151 * e1 ** 3 / 96) * math.sin(6 * mu)
    c = ep * math.cos(p) ** 2; t = math.tan(p) ** 2; s = 1 - e2 * math.sin(p) ** 2
    n = a / math.sqrt(s); r = a * (1 - e2) / s ** 1.5; d = (x - 500000) / (n * k0)
    la = p - (n * math.tan(p) / r) * (d ** 2 / 2 - (5 + 3 * t + 10 * c - 4 * c ** 2 - 9 * ep) * d ** 4 / 24)
    lo = (d - (1 + 2 * t + c) * d ** 3 / 6 + (5 - 2 * c + 28 * t - 3 * c ** 2 + 8 * ep + 24 * t ** 2) * d ** 5 / 120) / math.cos(p)
    return math.degrees(la), zone * 6 - 183 + math.degrees(lo)

# ---- Italy ----------------------------------------------------------------------------------------------------------

@adapter
def it_aspi_video():
    """Autostrade per l'Italia and the companies on its server: 5-10 s clips the operator renews about every 5 minutes."""
    out = []
    for w in getjson("https://viabilita.autostrade.it/json/webcams.json")["webcams"]:
        u = ((w.get("frames") or {}).get("V") or {}).get("t_url")
        if u and w.get("n_crd_lat"):
            out.append(row(w["n_crd_lat"], w["n_crd_lon"], "s~mp4", 300, "autostrade-video", "IT", w.get("t_des_pub") or w.get("t_des"), "https://video.autostrade.it/video-mp4_hq/" + u))
    return out

@adapter
def it_infoviaggiando():
    """Autostrade Alto Adriatico, CAV and Brescia-Padova (A4, A23, A28, A31, A34, A57): one page holds the list as HTML-escaped JSON."""
    import html
    t = html.unescape(text("https://www.infoviaggiando.it/it/webcam"))
    out = []
    for m in re.finditer(r'\{"GeoLatY":[^{}]+\}', t):
        c = json.loads(m.group(0))
        out.append(row(c["GeoLatY"], c["GeoLonX"], "s", 60, "infoviaggiando", "IT", c["TitleH1"], "https://www.infoviaggiando.it/webcam/webcamimage?ipAddr=" + urllib.parse.quote(c["ip"], safe="") + "&progr=0"))
    return out

# ---- Spain ----------------------------------------------------------------------------------------------------------

@adapter
def es_euskadi():
    """Traffic cameras of the Basque Country (Open Data Euskadi, CC BY 4.0): all agencies; only entries that name a picture."""
    out = []; page = 1; pages = 1
    while page <= pages:
        j = getjson(f"https://api.euskadi.eus/traffic/v1.0/cameras?_page={page}"); pages = j["totalPages"]; page += 1
        for c in j["cameras"]:
            u = (c.get("urlImage") or "").strip()
            if "bizkaimove" not in u: continue  # 2026-12-22: www.bilbao.eus 403, www.trafikoa.eus no answer, Vitoria one card for all
            la, ln = float(c["latitude"]), float(c["longitude"])
            if la > 90: la, ln = utm_to_wgs84(ln, la, 30)
            out.append(row(la, ln, "s", 180, "euskadi", "ES", f"{c.get('road') or ''} {c['cameraName']}", u))
    return out

@adapter
def es_meteogalicia():
    """MeteoGalicia weather cameras (Xunta de Galicia open data, credit required)."""
    return [row(c["lat"], c["lon"], "s^beach_nature", 300, "meteogalicia", "ES", c["nomeCamara"], c["imaxeCamara"])
            for c in getjson("https://servizos.meteogalicia.gal/mgrss/observacion/jsonCamaras.action")["listaCamaras"]]

# ---- worldwide lists, cut to these countries -----------------------------------------------------------------------

EMEA = set("""IT ES AT DE FR CZ CH FI NO SI HR GR HU PL RU NL PT BE EE SK RO IE DK TR AE SA QA KW BH OM ZA GB SE LV LT BG RS BA ME MK AL XK IS LU
UA BY MD CY MT AD LI MC SM GI FO MA TN EG DZ KE NG JO LB GE AM AZ IM JE GG GL KZ KG UZ IQ SN CI GH TZ UG NA BW ZW ZM MZ AO MG MU RE SC CV""".split())
_polys = None
def cc_of(la, ln, near=0.25):
    """ISO-2 country of a point (Natural Earth 1:50m, public domain, downloaded once); a point at sea takes the nearest coast within ~25 km."""
    global _polys
    import math
    if _polys is None:
        p = os.path.join(HERE, "cache", "ne50_countries.geojson"); os.makedirs(os.path.dirname(p), exist_ok=True)
        if not os.path.exists(p): open(p, "w", encoding="utf-8").write(text("https://raw.githubusercontent.com/nvkelso/natural-earth-vector/master/geojson/ne_50m_admin_0_countries.geojson"))
        _polys = []
        for f in json.load(open(p, encoding="utf-8"))["features"]:
            g = f["geometry"]; cc = f["properties"].get("ISO_A2_EH") or f["properties"].get("ISO_A2")
            for q in (g["coordinates"] if g["type"] == "MultiPolygon" else [g["coordinates"]]):
                xs = [c[0] for c in q[0]]; ys = [c[1] for c in q[0]]; _polys.append((min(xs), min(ys), max(xs), max(ys), cc, q))
    def inside(r):
        c = False; j = len(r) - 1
        for i in range(len(r)):
            if (r[i][1] > la) != (r[j][1] > la) and ln < (r[j][0] - r[i][0]) * (la - r[i][1]) / (r[j][1] - r[i][1]) + r[i][0]: c = not c
            j = i
        return c
    for a, b, c, d, cc, q in _polys:
        if a <= ln <= c and b <= la <= d and inside(q[0]) and not any(inside(h) for h in q[1:]): return cc
    best = (near, "")
    for a, b, c, d, cc, q in _polys:
        if a - near <= ln <= c + near and b - near <= la <= d + near:
            for x, y in q[0]:
                e = math.hypot(y - la, (x - ln) * math.cos(math.radians(la)))
                if e < best[0]: best = (e, cc)
    return best[1]

@adapter
def osm_webcams():
    """OpenStreetMap objects tagged contact:webcam / webcam, from the open-webcam-atlas index (ODbL 1.0, (c) OpenStreetMap contributors).
    Only its OpenStreetMap rows are used, never its Windy rows. Hosts that are other directories or archives are left out."""
    skip = ("web.archive.org", "windy.com", "webcamgalore", "worldcam", "webcams.travel", "google", "wikimedia", "foto-webcam.eu", "informo.madrid.es", "balticlivecam", "tokenhash", "sig=", "ristmikud.tallinn.ee")  # an address signed for somebody stays theirs; the last server did not answer on 2026-12-22
    st, ct, b, _ = get("https://raw.githubusercontent.com/jaydenbarnescs-tech/open-webcam-atlas/HEAD/data/cameras.json", timeout=200, maxbytes=90_000_000)
    out = []
    for x in json.loads(b.decode("utf-8")):
        if x["src"] != "OpenStreetMap": continue
        u = x["stream"] or x["video"] or x["embed"] or x["img"]
        if not u or any(s in u for s in skip): continue
        cc = cc_of(x["lat"], x["lon"])
        if cc not in EMEA: continue
        k = "h" if x["stream"] else "s~mp4" if x["video"] else "p" if x["embed"] else "s"
        y = re.search(r"youtube(?:-nocookie)?\.com/embed/([\w-]{11})", u)
        if y or "youtube" in u: continue  # a YouTube broadcast ends without notice and is not checked here
        cat = {"traffic": "", "city": "^city_street", "scenic": "^beach_nature", "beach": "^beach_nature", "nature": "^beach_nature", "weather": "^beach_nature"}.get(x["cat"], "^other")
        out.append(row(x["lat"], x["lon"], k + cat, 300, "osm-webcams", cc, x["name"] or "Webcam", u))
    return out

@adapter
def foto_webcam_eu():
    """foto-webcam.eu, the operators' own metadata feed. Links to the pages are welcome (imprint); shown as the operator's page picture."""
    out = []
    for c in getjson("https://www.foto-webcam.eu/webcam/include/metadata.php")["cams"]:
        if c.get("offline") or c.get("hidden") or not c.get("latitude"): continue
        cc = (c.get("country") or "").upper() or cc_of(c["latitude"], c["longitude"])
        out.append(row(c["latitude"], c["longitude"], "s^beach_nature", max(600, int(c.get("captureInterval") or 600)), "foto-webcam.eu", cc, c["name"], c["imgurl"].replace("/400.jpg", "/1200.jpg")))
    return out

# ---- Norway, Finland, Germany, Poland, United Kingdom, Russia ------------------------------------------------------------

@adapter
def no_vegvesen():
    """Statens vegvesen DATEX camera layer (NLOD, credit "Statens vegvesen"): every camera; the ones flagged hls as live video."""
    out = []
    for p, la, ln in geojson_points(getjson("https://ogckart-sn1.atlas.vegvesen.no/datex_3_1/ows?service=WFS&version=2.0.0&request=GetFeature&typeNames=datex_3_1:CctvSimple_v2&outputFormat=application/json&srsName=EPSG:4326", timeout=90)):
        if p["STATUS_STILL_IMAGE_AVAILABILITY"] != "videoOrImagesAvailable": continue
        name = f"{p['ROAD_NUMBER'] or ''} {p['DESCRIPTION'] or ''} - {p['ORIENTATION_DESCRIPTION'] or ''}".strip(" -")
        if p["VIDEO_ENCODING_STANDARD"] == "hls": out.append(row(la, ln, "h", 10, "vegvesen-video", "NO", name, f"https://kamera.vegvesen.no/public/{p['CAMERA_ID']}/manifest.m3u8"))
        else: out.append(row(la, ln, "s", 300, "vegvesen", "NO", name, p["STILL_IMAGE_URL"]))
    return out

@adapter
def fi_oulu():
    """City of Oulu traffic cameras (oulunliikenne.fi open interface); the national weather cameras in the same list are left to Digitraffic."""
    q = json.dumps({"query": "{cameras{name lat lon presets{imageUrl presentationName}}}"}).encode()
    out = []
    for c in getjson("https://api.oulunliikenne.fi/proxy/graphql", data=q, headers={"Content-Type": "application/json"})["data"]["cameras"]:
        for p in c["presets"]:
            if p["imageUrl"] and "digitraffic" not in p["imageUrl"]:
                out.append(row(c["lat"], c["lon"], "s^city_street", 300, "oulu", "FI", f"{c['name']} {p['presentationName'] or ''}", p["imageUrl"]))
    return out

@adapter
def pl_zdw_krakow():
    """Regional roads of Lesser Poland (ZDW Krakow), the operator's new camera page; img/<id>.jpg is renewed every 5 minutes."""
    return [row(c["lat"], c["lon"], "s", 300, "zdw-krakow", "PL", f"{c['road']} {c['place']} {c['slot']}", "https://kamery.ezdw.pl/" + c["img"].split("?")[0])
            for c in getjson("https://kamery.ezdw.pl/data/kamery.json")["cameras"] if c.get("lat") and c.get("img")]

@adapter
def uk_tfl_clips():
    """Transport for London JamCams (Powered by TfL Open Data): 5-10 s MP4 clips renewed every few minutes."""
    out = []
    for c in getjson("https://api.tfl.gov.uk/Place/Type/JamCam", timeout=90):
        p = {x["key"]: x["value"] for x in c["additionalProperties"]}
        if p.get("available") == "true" and p.get("videoUrl"):
            out.append(row(c["lat"], c["lon"], "s~mp4", 300, "tfl-jamcam", "GB", f"{c['commonName']} {p.get('view') or ''}", p["videoUrl"]))
    return out

# ---- the Alps: Open Data Hub of South Tyrol (CC0 for the listed rows) ----------------------------------------------------

@adapter
def odh_webcams():
    """Open Data Hub WebcamInfo. The feratel records (CC0; AT, DE, IT, CH, CZ, SK, ES ...) name the camera number: its current picture is at a
    fixed address, 720x405. The other records give the picture itself or, without one, the operator's player page."""
    out = []; page = pages = 1
    while page <= pages:
        j = getjson(f"https://tourism.api.opendatahub.com/v1/WebcamInfo?pagesize=1000&pagenumber={page}&active=true", timeout=120); pages = j["TotalPages"]; page += 1
        for x in j["Items"]:
            g = next((p for p in x.get("GpsInfo") or [] if p.get("Latitude")), None)
            if not g: continue
            w = x.get("WebCamProperties") or {}; u = (w.get("WebcamUrl") or "").strip()
            cc = cc_of(g["Latitude"], g["Longitude"]); d = x.get("Detail") or {}
            name = next((d[l]["Title"] for l in ("en", "it", "de") if d.get(l) and d[l].get("Title")), None) or x.get("Shortname") or "Webcam"
            cam = ((x.get("Mapping") or {}).get("feratel") or {}).get("panid") if x["Source"] == "feratel" else None
            if cam:
                out.append(row(g["Latitude"], g["Longitude"], "s^beach_nature", 1800, "feratel", cc, name, f"https://wtvpict.feratel.com/picture/37/{cam}.jpeg")); continue
            pic = next((i["ImageUrl"] for i in x.get("ImageGallery") or [] if i.get("ImageUrl")), "")
            still = next((v for v in (u, pic) if re.search(r"\.(?:jpe?g|png|webp)(?:\?|$)", v, re.I)), None)
            if still: out.append(row(g["Latitude"], g["Longitude"], "s^beach_nature", 300, "southtyrol-odh", cc, name, still.replace(" ", "%20")))
            elif u.startswith("http"): out.append(row(g["Latitude"], g["Longitude"], "p^beach_nature", 300, "southtyrol-odh", cc, name, u.replace(" ", "%20")))
    return out

@adapter
def pl_webcamera():
    """WebCamera.pl, the operator's own map of its live cameras (Poland): each camera has a public page with the live player. Kind p, the page itself;
    its terms (regulamin of 23 January 2023) say nothing against links. Paused cameras are left out."""
    t = text("https://www.webcamera.pl/mapa"); i = t.index("MAP_MARKERS = ") + 14
    out = []
    for c in json.JSONDecoder().raw_decode(t[i:])[0].values():
        if c.get("is_inactive") or not c.get("lat"): continue
        la, ln = float(c["lat"]), float(c["lng"]); cc = cc_of(la, ln)
        if cc in EMEA: out.append(row(la, ln, "p^city_street", 60, "webcamera.pl", cc, c["name"], c["url"]))
    return out

# ---- France -----------------------------------------------------------------------------------------------------------

def lambert93_to_wgs84(x, y):
    import math
    e = 0.0818191910428158; n = 0.7256077650532670; c = 11754255.4260960; xs = 700000.0; ys = 12655612.0498760
    r = math.hypot(x - xs, y - ys); g = math.atan((x - xs) / (ys - y)); iso = -math.log(r / c) / n
    p = 2 * math.atan(math.exp(iso)) - math.pi / 2
    for _ in range(12): p = 2 * math.atan(((1 + e * math.sin(p)) / (1 - e * math.sin(p))) ** (e / 2) * math.exp(iso)) - math.pi / 2
    return math.degrees(p), 3 + math.degrees(g / n)

def _bison_fute():
    """The feature list behind the map of bison-fute.gouv.fr: folder = time of the last run (French local time)."""
    import datetime
    d = getjson("https://www.bison-fute.gouv.fr/data/iteration/date.json")[0]
    for h in (1, 2, 0):
        s = (datetime.datetime.fromtimestamp(d / 1000, datetime.timezone.utc) + datetime.timedelta(hours=h)).strftime("%Y%m%d-%H%M%S")
        st, ct, b, _ = get(f"https://www.bison-fute.gouv.fr/data/data-{s}/trafic/maintenant/camerasOL6/camerasOL6.json")
        if st == 200: j = json.loads(b.decode("utf-8")); return j.get("features", j) if isinstance(j, dict) else j
    raise RuntimeError("no camera list in the last run")

@adapter
def fr_bisonfute():
    """Bison Fute, the State's traffic service: cameras of the regional road directions (DIR) and the motorway companies (APRR, AREA, ASF, Cofiroute,
    Escota, Sanef ...): MP4 clips renewed every 2 minutes or so at a fixed address; a few are pictures."""
    out = []
    for f in _bison_fute():
        p = f["properties"]
        if not p.get("fluxCameraOk") or not p.get("sourceFlux"): continue
        la, ln = lambert93_to_wgs84(*f["geometry"]["coordinates"])
        out.append(row(la, ln, "s~mp4" if p["typeFlux"] == "VIDEO" else "s", max(60, int(p.get("delaiRafraichissement") or 120)), "bison-fute", "FR",
                       f"{p['libelleCamera']} ({p['gestionnaire']})", urllib.parse.urljoin("https://www.bison-fute.gouv.fr/", p["sourceFlux"])))
    return out

@adapter
def fr_gieat():
    """More motorway clips of the same State programme (gieat.viewsurf.com, the address redirects to the newest clip). Camera numbers and positions
    from a public ArcGIS layer; cameras within 700 m of one in the Bison Fute list on the same road, and cameras showing the "indisponible" clip, are left out."""
    import math
    have = [(la, ln, set(re.findall(r"[AN]\d+", n))) for la, ln, n in ((*lambert93_to_wgs84(*f["geometry"]["coordinates"]), f["properties"]["libelleCamera"]) for f in _bison_fute())]
    j = getjson("https://services.arcgis.com/wD478ElH9JFhKjT3/arcgis/rest/services/Webcams_routefrance/FeatureServer/0/query?where=1%3D1&outFields=id,description,latitude,longitude&f=json&resultRecordCount=1000")
    out = []; seen = set()
    for f in j["features"]:
        a = f["attributes"]; la, ln = a["latitude"], a["longitude"]; roads = set(re.findall(r"[AN]\d+", a["description"] or ""))
        if a["id"] in seen or any(math.hypot((la - x) * 111320, (ln - y) * 111320 * math.cos(math.radians(la))) < 700 and (not roads or not r or roads & r) for x, y, r in have): continue
        seen.add(a["id"]); u = f"https://gieat.viewsurf.com/?id={a['id']}&action=mediaRedirect"
        st, ct, b, fu = get(u, maxbytes=20000)
        if st == 200 and "video" in ct and "indisponib" not in fu: out.append(row(la, ln, "s~mp4", 600, "gieat", "FR", a["description"], u))
    return out

# ---- public ArcGIS layers of authorities -------------------------------------------------------------------------------

def arcgis(url, fields="*"):
    """(attributes, lat, lng) of every point of a public ArcGIS layer."""
    off = 0
    while True:
        j = getjson(url + "/query?" + urllib.parse.urlencode({"where": "1=1", "outFields": fields, "f": "json", "outSR": 4326, "resultOffset": off}), timeout=60)
        fs = j.get("features", [])
        for f in fs:
            g = f.get("geometry") or {}
            if "points" in g and g["points"]: g = {"x": g["points"][0][0], "y": g["points"][0][1]}
            if g.get("y") and g["y"] != "NaN": yield f["attributes"], g["y"], g["x"]
        off += len(fs)
        if not fs or not j.get("exceededTransferLimit"): return

_OTHER_LISTS = ("windy.com", "skylinewebcams", "youtu", "whatsupcams", "webcamgalore", "viewsurf.com", "outdooractive", "authToken", "3bmeteo", "google", "facebook")
def _media_kind(u):
    p = u.split("?")[0].lower()
    if p.endswith(".mp4"): return "s~mp4"
    if p.endswith(".m3u8"): return "h"
    return "s" if re.search(r"\.(jpe?g|png|webp|gif)$", p) else "p"

@adapter
def it_lombardia_pc():
    """Webcam layer of the Lombardy civil protection (ProtCiv, public ArcGIS layer): rivers, lakes, passes and towns, with each operator's own address.
    Autostrade per l'Italia has its own adapter; other directories and bare device addresses are left out."""
    out = []
    for a, la, ln in arcgis("https://services1.arcgis.com/XannvQVnsM1hoZyv/arcgis/rest/services/Webcam/FeatureServer/0"):
        u = (a.get("LINK") or "").strip()
        if not u.startswith("http") or re.match(r"https?://[\d.]+[:/]", u) or "video.autostrade.it" in u or any(s in u for s in _OTHER_LISTS): continue
        k = _media_kind(u); u = re.sub(r"[?&](?:rand|t|v|timestamp|nocache|ts)=[\d.]+$", "", u) if k != "p" else u
        road = any(s in u for s in ("satapweb", "autoviapadana", "itpspa", "autobspd", "serravalle"))
        out.append(row(la, ln, k + ("" if road else "^beach_nature"), 300, "lombardia-pc", cc_of(la, ln) or "IT", a.get("NOME"), u))
    return out

@adapter
def ch_geneve():
    """Canton of Geneva, traffic cameras (SITG open data)."""
    out = []
    for a, la, ln in arcgis("https://vector.sitg.ge.ch/arcgis/rest/services/INFOMOB_CAMERA/MapServer/0"):
        for u in dict.fromkeys(x for x in (a.get("IMAGE_ALLER"), a.get("IMAGE_RETOUR")) if x):
            out.append(row(la, ln, "s", 60, "geneve-infomob", "CH", f"{a['NOM']} {a.get('DIRECTION_ALLER') if u == a.get('IMAGE_ALLER') else a.get('DIRECTION_RETOUR')}", u))
    return out

@adapter
def es_lapalma():
    """Cabildo de La Palma open data: webcams of the island, each operator's own address."""
    out = []
    for a, la, ln in arcgis("https://services.arcgis.com/hkQNLKNeDVYBjvFE/arcgis/rest/services/webcam/FeatureServer/0"):
        u = (a.get("web") or "").strip()
        if u.startswith("http") and not any(s in u for s in _OTHER_LISTS): out.append(row(la, ln, _media_kind(u) + "^beach_nature", 300, "la-palma", "ES", f"{a.get('Municipio') or 'La Palma'} - {a.get('Propietari') or ''}".strip(" -"), u))
    return out

@adapter
def es_fgc():
    """Ferrocarrils de la Generalitat de Catalunya: webcams of its mountain resorts (open data, CC BY 4.0); the operator's player page."""
    j = getjson("https://dadesobertes.fgc.cat/api/explore/v2.1/catalog/datasets/webcams-actives-tim/records?limit=100")
    return [row(c["coordenadas"]["lat"], c["coordenadas"]["lon"], "p^beach_nature", 600, "fgc", "ES", f"{c['name_bu']} {c['nom_servei']}", c["url"]) for c in j["results"] if c.get("coordenadas") and c.get("url")]

@adapter
def at_oebb():
    """OeBB Infrastruktur: cameras of its railway building sites."""
    return [row(la, ln, "s^rail", 900, "oebb", "AT", a["NAME"], "https:" + a["LINK_CAM"]) for a, la, ln in arcgis("https://services5.arcgis.com/jHdCsOKkBSDKvuhr/arcgis/rest/services/AGOL_WEBCAMS/FeatureServer/16") if (a.get("LINK_CAM") or "").startswith("//")]

# ---- positions worked out once for lists that give none -----------------------------------------------------------------
# ASTM group: kilometre in the camera name measured along the OpenStreetMap geometry of the motorway, or the junction it is named after (about 1 km);
# HAK: the junction, tunnel or port of that name in OpenStreetMap, or the position of the base list ((c) OpenStreetMap contributors, ODbL).
ASTM_POS = json.loads('{"1147": [45.11929, 7.71157], "1109": [45.16324, 7.79174], "1130": [45.21257, 7.89682], "1102": [45.23892, 7.96415], "1121": [45.31273, 8.06353], "1124": [45.43887, 8.23744], "1126": [45.45471, 8.33325], "1113": [45.46445, 8.4374], "1117": [45.47396, 8.56533], "1119": [45.46846, 8.67124], "1107": [45.48504, 8.85131], "1148": [45.5114, 9.0537], "1264": [45.05085, 9.86214], "1266": [45.06462, 9.9519], "1283": [45.10059, 10.02296], "1267": [45.17373, 10.0859], "1269": [45.23669, 10.11807], "1273": [45.41097, 10.19281], "1275": [45.46694, 10.21947], "1009": [45.09153, 7.41838], "1001": [45.09199, 7.41335], "1002": [45.09359, 7.40038], "1008": [45.101, 7.17], "1003": [45.074, 6.888], "1004": [45.074, 6.888], "1007": [45.031, 6.832], "1010": [45.079, 6.701], "1000": [45.077, 6.705], "173": [44.84788, 10.22547], "384": [44.68709, 10.08331], "186": [44.56743, 9.95286], "386": [44.49071, 9.94558], "171": [44.46326, 9.93159], "175": [44.422, 9.92], "174": [44.35359, 9.89669], "172": [44.165, 9.925], "443": [44.86225, 7.74792], "476": [44.59957, 7.76065], "477": [44.54235, 7.78654], "806": [44.47363, 7.82803], "397": [44.40368, 7.93174], "411": [44.3722, 8.08165], "399": [44.35828, 8.17031], "820": [44.35768, 8.184], "479": [44.36152, 8.20482], "419": [44.32971, 8.35083], "403": [44.31637, 8.37921], "433": [44.29676, 8.42895], "832": [45.741, 7.611], "878": [45.67202, 7.68238], "879": [45.74156, 7.47786], "896": [45.593, 7.795], "511": [44.47609, 7.69382], "569": [44.66397, 7.8692], "1723": [45.56425, 9.39188], "1735": [45.54674, 9.42116], "1610": [45.50765, 9.44164], "1701": [45.42782, 9.42143], "1758": [45.35114, 9.3533]}')
HAK_POS = json.loads('{"Lučko": [43.503, 16.44248], "Demerje": [45.73135, 15.87524], "Jastrebarsko": [45.64732, 15.6824], "Karlovac": [45.1315, 14.28452], "Vukova Gorica": [45.45397, 15.37521], "Ogulin": [45.24099, 15.26879], "Modruš": [45.13152, 15.24929], "Mala Kapela": [45.09346, 15.22473], "Brinje": [45.02696, 15.15832], "Žuta Lokva": [44.96754, 15.09184], "Bosiljevo 2": [45.40728, 15.25217], "Otočac": [44.8929, 15.19073], "Perušić": [44.66969, 15.41972], "Gospić": [44.57342, 15.42698], "Gornja Ploča": [44.43759, 15.62291], "Sveti Rok sjever": [44.30393, 15.67772], "Rovanjska (Maslenica)": [44.23899, 15.53252], "Posedarje": [44.21672, 15.45352], "Zadar centar (Zadar 1)": [44.18932, 15.43434], "Zadar istok (Zadar 2)": [44.11616, 15.44239], "Benkovac": [44.01287, 15.58226], "Prokljan": [43.85681, 15.84294], "Mokrice": [43.85278, 15.85753], "Skradin": [43.83885, 15.88382], "Krka": [43.8042, 15.91748], "Draga": [45.32306, 14.49217], "Šibenik": [43.76683, 15.93313], "Dabar": [43.69532, 16.02785], "Vučevica": [43.5898, 16.40462], "Dugopolje": [45.34297, 14.42965], "Bisko": [43.56378, 16.68659], "Blato na Cetini": [43.4644, 16.84489], "Šestanovac": [43.44333, 16.91506], "Zagvozd": [43.40455, 17.02928], "Ravča": [42.65237, 18.15929], "Vrgorac": [43.1891, 17.37922], "Ploče.": [45.735, 16.01032], "Mali Prolog": [46.0995, 16.28395], "Kobiljača": [45.83273, 15.71929], "Puljani": [45.9928, 16.28657], "Karamatići": [45.75429, 16.27449], "Duboka": [42.95376, 17.52905], "Blaca": [42.91868, 17.52712], "Brijesta": [42.90834, 17.5341], "Korenica": [44.66971, 15.41969], "Zagreb - Av. Dubrovnik": [45.84261, 18.84913], "Dubrovnik": [42.65788, 18.08574], "Brestova": [45.1672, 17.67544], "Porozina (Cres)": [45.04042, 18.70307], "Valbiska (Krk)": [45.3119, 14.52405], "Merag (Cres)": [45.02902, 14.49777], "Stinica": [44.23824, 15.52925], "Lopar  (Rab)": [44.83777, 14.72139], "Mišnjak (Rab)": [44.12005, 15.43698], "Prizna": [45.77754, 15.99991], "Žigljen (Pag)": [44.01195, 15.58351], "Zadar": [45.09346, 15.22473], "Gaženica (Zadar)": [43.72581, 15.97973], "Supetar (Brač)": [43.38588, 16.55487], "Stari Grad (Hvar)": [43.18136, 16.57612], "Sućuraj (Hvar)": [43.16988, 16.44104], "Drvenik": [43.15478, 17.24897], "Lupoglav": [45.34584, 14.11313], "Učka (Kvarner)": [45.36078, 14.33807], "Učka": [45.34056, 14.46822], "Učka (Istra)": [45.36078, 14.33807], "Vranja": [45.32442, 14.1649], "Cerovlje": [45.27584, 14.01855], "Kanfanar": [45.10849, 13.81681], "Bregana": [45.84469, 15.69175], "Samobor": [45.83122, 15.72456], "Sveta Nedelja": [45.79586, 15.78794], "Zagreb-zapad (Jankomir)": [45.78658, 15.85555], "Zagreb-zapad": [45.78658, 15.85555], "Buzin": [45.75278, 15.99628], "Jakuševec": [45.75052, 16.01141], "Kosnica": [45.76793, 16.09431], "Rugvica": [45.76338, 16.22846], "Bajakovo": [45.04787, 19.10228], "Ivanić Grad": [45.68701, 16.38499], "Križ": [45.65923, 16.49215], "Popovača": [45.5615, 16.58887], "Kutina": [45.46087, 16.75761], "Novska": [45.33064, 16.93897], "Okučani": [45.22914, 17.21249], "Nova Gradiška": [45.22723, 17.40776], "Lužani": [45.16781, 17.67289], "Velika Kopanica": [45.13208, 18.40272], "Babina Greda": [45.11161, 18.56527], "Lipovac": [45.04889, 19.06804]}')

@adapter
def it_astm_clips():
    """ASTM group motorways (SATAP A4, Autovia Padana A21, SITAF A32, SALT A15, Autostrada dei Fiori A6, SAV A5, Asti-Cuneo A33, TEEM A58): MP4 clips."""
    import html
    out = []
    for road, u in (("A4", "https://www.satapweb.it/webcam-a4/"), ("A21", "https://www.autoviapadana.it/webcam/"), ("A32", "https://www.sitaf.it/webcam-a32/"), ("A15", "https://www.salt.it/webcam/"),
                    ("A6", "https://www.autostradadeifiori.it/webcam/"), ("A5", "https://www.sav-a5.it/webcam/"), ("A33", "https://www.asticuneo.it/webcam/"), ("A58", "https://www.tangenziale.esterna.it/webcam/")):
        name = ""
        for m in re.finditer(r'<h[1-6][^>]*>(.*?)</h[1-6]>|href="([^"?]+?\.mp4)', html.unescape(text(u)), re.S):
            if m.group(1) is not None: name = " ".join(re.sub("<[^>]+>", " ", m.group(1)).split()); continue
            p = ASTM_POS.get(re.search(r"/(\d+)\.mp4", m.group(2)).group(1))
            if p: out.append(row(p[0], p[1], "s~mp4", 300, "astm-motorways", "IT", f"{road} {name}", m.group(2)))
    return out

@adapter
def hr_hak():
    """Croatian Auto Club (m.hak.hr, the club's page for phones): every view of motorways, bridges, ferries, Istria and Zagreb; pictures renewed every 10-20 s."""
    out = []
    for g in (1, 3, 4, 5, 6, 7):
        t = text(f"https://m.hak.hr/kamera.asp?g={g}", "cp1250")
        for k in dict.fromkeys(re.findall(r"k=(\d+)", t)):
            p = text(f"https://m.hak.hr/kamera.asp?g={g}&k={k}", "cp1250"); m = re.search(r"graytitle'>([^<]+)", p); q = HAK_POS.get(m.group(1)) if m else None
            if not q: continue
            for view, i in re.findall(r"class='sitno' align='left'>([^<]*)</td>.*?src='cam\.asp\?id=(\d+)'", p, re.S):
                out.append(row(q[0], q[1], "s", 20, "hak", cc_of(q[0], q[1]) or "HR", f"{m.group(1)} - {view}", f"https://m.hak.hr/cam.asp?id={i}"))
    return out

# ---- Czechia ----------------------------------------------------------------------------------------------------------

def krovak_to_wgs84(x, y):
    """S-JTSK / Krovak East North (EPSG:5514, negative metres) to WGS84 degrees: inverse projection, then a 7-parameter shift (about 1-2 m)."""
    import math
    X, Y = -y, -x; a, e2 = 6377397.15508, 0.006674372230614; e = math.sqrt(e2)
    n = 0.97992470462083; rho0 = 12310230.12797036; sin_uq, cos_uq = 0.863499969506341, 0.504348889819882
    sin_vq, cos_vq = 0.420215144586493, 0.907424504992097; alfa = 1.000597498371542; k2 = 1.003419163966575
    rho = math.hypot(X, Y); eps = 2 * math.atan(Y / (rho + X)); d = eps / n; s = 2 * math.atan(math.exp(1 / n * math.log(rho0 / rho))) - math.pi / 2
    ss, cs = math.sin(s), math.cos(s); su = sin_uq * ss - cos_uq * cs * math.cos(d); cu = math.sqrt(1 - su * su)
    sdv = math.sin(d) * cs / cu; cdv = math.sqrt(1 - sdv * sdv); sv = sin_vq * cdv - cos_vq * sdv; cv = cos_vq * cdv + sin_vq * sdv
    lj = 2 * math.atan(sv / (1 + cv)) / alfa; t = math.exp(2 / alfa * math.log((1 + su) / cu / k2)); p = (t - 1) / (t + 1); p1 = None
    while p1 is None or abs(p - p1) > 1e-15: p1 = p; p = t * math.exp(e * math.log((1 + e * p) / (1 - e * p))); p = (p - 1) / (p + 1)
    bj = math.atan(p / math.sqrt(1 - p * p)); h = 245.0
    N = a / math.sqrt(1 - e2 * math.sin(bj) ** 2)
    x1 = (N + h) * math.cos(bj) * math.cos(lj); y1 = (N + h) * math.cos(bj) * math.sin(lj); z1 = ((1 - e2) * N + h) * math.sin(bj)
    dx, dy, dz, wx, wy, wz, m = 570.69, 85.69, 462.84, -4.99821 / 206264.806, -1.58676 / 206264.806, -5.2611 / 206264.806, 3.543e-6
    x2 = dx + (1 + m) * (x1 + wz * y1 - wy * z1); y2 = dy + (1 + m) * (-wz * x1 + y1 + wx * z1); z2 = dz + (1 + m) * (wy * x1 - wx * y1 + z1)
    A, E2 = 6378137.0, 0.00669437999014; r = math.hypot(x2, y2); b = math.atan2(z2, r * (1 - E2))
    for _ in range(6): b = math.atan2(z2 + E2 * A / math.sqrt(1 - E2 * math.sin(b) ** 2) * math.sin(b), r)
    return math.degrees(b), math.degrees(math.atan2(y2, x2))

@adapter
def cz_dopravniinfo():
    """National traffic information of Czechia (RSD, dopravniinfo.gov.cz): the cameras of its map, asked region by region (statistical region codes);
    the picture is at a fixed address per camera. Cameras whose last picture is older than two days are left out."""
    import datetime
    seen = {}
    for reg in (19, 27, 35, 43, 51, 60, 78, 86, 94, 108, 116, 124, 132, 141):
        for c in getjson(f"https://api.dopravniinfo.cz/RegionData.ashx?region={reg}", timeout=60)["Camera"]: seen[c["Id"]] = c
    old = (datetime.datetime.now(datetime.timezone.utc) - datetime.timedelta(days=2)).strftime("%Y-%m-%d %H:%M:%SZ"); out = []
    for i, c in seen.items():
        if (c.get("DataStamp") or "") < old: continue
        la, ln = krovak_to_wgs84(c["X"], c["Y"]); v = clean(c.get("Viewport"))
        out.append(row(la, ln, "s", 120, "dopravniinfo", "CZ", c["Title"] + (f" - {v}" if v else ""), f"https://api.dopravniinfo.cz/CameraImage.ashx?camera={i}"))
    return out

@adapter
def cz_plzen():
    """City of Pilsen webcams, live HLS from the academic network's CDN; positions = the square, street or office each camera is named after."""
    pos = {1: (49.74725, 13.37759), 2: (49.74906, 13.37420), 3: (49.74767, 13.38126), 4: (49.74721, 13.41112), 5: (49.72460, 13.40048), 13: (49.73204, 13.40349)}
    out = []
    for n, (la, ln) in pos.items():
        t = text(f"https://webkamery.plzen.eu/kamera{n}.html"); u = re.search(r"https://cdn[^\"']+m3u8", t); h = re.search(r"<title>(?:Webkamera - )?([^<]+)", t)
        if u: out.append(row(la, ln, "h^city_street", 10, "plzen", "CZ", "Plzeň, " + h.group(1), u.group(0)))
    return out

# ---- southern Africa, Luxembourg, Bosnia, Isle of Man ------------------------------------------------------------------

@adapter
def za_itraffic():
    """i-traffic.co.za (SANRAL): the map lists about 1,240 cameras, the base list has 730. Names of the others come from the map's tooltip (1 request each)."""
    import gzip, html
    base = gzip.open(os.path.join(HERE, "opencctv-base.bin"), "rt", encoding="utf-8").read(); out = []
    for c in getjson("https://www.i-traffic.co.za/map/mapIcons/Cameras", timeout=60):
        u = "https://www.i-traffic.co.za/map/Cctv/" + c["itemId"]
        if u + "\n" in base: continue
        st, ct, b, _ = get(f"https://www.i-traffic.co.za/tooltip/Cameras/{c['itemId']}?lang=en&noCss=true")
        m = re.search(r"<b>([^<]+)</b>", b.decode("utf-8", "replace")) if st == 200 else None
        out.append(row(c["location"][0], c["location"][1], "s", 10, "itraffic", "ZA", html.unescape(m.group(1)) if m else "CCTV " + c["itemId"], u))
    return out

@adapter
def lu_cita_live():
    """CITA Luxembourg: one live stream per motorway (HLS, the views change); placed at the middle of the motorway."""
    out = []
    for r, la, ln in (("a1", 49.6570, 6.2590), ("a3", 49.5400, 6.1340), ("a4", 49.5530, 6.0400), ("a6", 49.6190, 6.0300), ("a7", 49.7420, 6.1300), ("a13", 49.5030, 6.1600)):
        m = re.search(r"https://[^\"' ]+\.m3u8", text(f"https://www.cita.lu/fr/live-stream/{r}.html"))
        if m: out.append(row(la, ln, "h", 10, "cita-live", "LU", f"{r.upper()} live (changing views)", m.group(0)))
    return out

@adapter
def ba_amsbih():
    """Automobile club of Bosnia and Herzegovina (AMSBIH): its own map page lists id, name, position and picture."""
    out = []
    for m in re.finditer(r'\{id:\d+,name:"([^"]+)",lat:([\d.]+),lng:([\d.]+),img:"([^"]+)"', text("https://kamere.amsbih.ba/")):
        la, ln = float(m.group(2)), float(m.group(3)); out.append(row(la, ln, "s", 300, "amsbih", cc_of(la, ln) or "BA", m.group(1), m.group(4)))
    return out

@adapter
def im_gov():
    """Isle of Man Government webcams (Mountain Road, Douglas); positions of the places in their names."""
    pos = {"bungalow1": (54.2507, -4.4640, "Bungalow south"), "bungalow2": (54.2508, -4.4638, "Bungalow, Laxey valley"), "bungalow3": (54.2509, -4.4639, "Bungalow north"), "douglas_00001": (54.1480, -4.4770, "Douglas promenade")}
    t = text("https://www.gov.im/webcams")
    return [row(la, ln, "s", 300, "gov-im", "IM", n, f"https://images.gov.im/webcams/{k}.jpg") for k, (la, ln, n) in pos.items() if f"webcams/{k}.jpg" in t]


@adapter
def ch_afbn():
    """Gotthard road and Schoellenen (AfBN, canton of Uri): the three cameras the base list does not have."""
    return [row(la, ln, "s", 60, "afbn", "CH", n, "https://webcam.afbn.ch/" + f) for la, ln, n, f in (
        (46.5437, 8.5727, "Gotthard Pass, Galleria dei Banchi", "H_OSG_018,070_N_KAM_001_Sued.jpg"), (46.5586, 8.5614, "Gotthard Pass, Hospiz", "H_OSG_017,200_S_KAM_001_Sued.jpg"), (46.6483, 8.5900, "Schöllenen", "H_SCH_002,542_N_KAM_001_Nord.jpg"))]

# Essex Highways names its cameras by junction; positions looked up once in OpenStreetMap (Nominatim), about 300 m; the page is read for which cameras exist.
ESSEX_POS = json.loads('{"10k01": [51.58362, 0.42473, "Fortune of War, Basildon"], "10k02": [51.57164, 0.54262, "Sadlers Farm West, Basildon"], "10k03": [51.56826, 0.54105, "Sadlers Farm NE, Basildon"], "10k04": [51.5938, 0.5075, "Nevendon north, Basildon"], "10k05": [51.593, 0.5078, "Nevendon south, Basildon"], "10k06": [51.58468, 0.44106, "A127 Noak Bridge, Basildon"], "10k07": [51.57371, 0.49112, "Broadmayne, Basildon"], "10k08": [51.56134, 0.45241, "Nether Mayne, Basildon"], "10k09": [51.55131, 0.46548, "A13 Five Bells, Basildon"], "02k01": [51.86809, 0.58186, "Galleys Corner roundabout, Braintree"], "07k01": [51.72647, 0.4806, "Army and Navy roundabout, Chelmsford"], "07k02": [51.7209, 0.50514, "Baddow bypass, Chelmsford"], "07k04": [51.71433, 0.44729, "Widford A414, Chelmsford"], "07k09": [51.7013, 0.523, "Howe Green A130/A12, Chelmsford"], "07k10": [51.646, 0.548, "Rettendon/A130, Chelmsford"], "07k11": [51.72686, 0.48092, "Parkway/Rainsford Lane, Chelmsford"], "07k12": [51.7575, 0.5165, "Boreham, Chelmsford"], "07k13": [51.74878, 0.47586, "Chelmer Valley Road/Valley Bridge, Chelmsford"], "07k14": [51.75613, 0.48597, "Chelmer Valley/Lawn Lane, Chelmsford"], "07k15": [51.72334, 0.45062, "Robjohns Road/Westway, Chelmsford"], "07k16": [51.72046, 0.45309, "Britvic roundabout, Chelmsford"], "07k17": [51.72686, 0.48092, "Parkway/High Chelmer, Chelmsford"], "07k19": [51.72139, 0.52616, "Sandon Park and Ride, Chelmsford"], "07k20": [51.72686, 0.48092, "Parkway/New London Road, Chelmsford"], "03k07": [51.90066, 0.89748, "Petrolea Close, Colchester"], "03k08": [51.89408, 0.89174, "Westway/Station Road, Colchester"], "03k09": [51.887, 0.83342, "Tollgate roundabout, Colchester"], "03k10": [51.89745, 0.91186, "Cowdray Avenue/Ipswich Road, Colchester"], "03k12": [51.88421, 0.93234, "Greenstead roundabout, Colchester"], "03k13": [51.88081, 0.78255, "Marks Tey, Colchester"], "03k14": [51.90887, 0.89974, "A134 Northern App Road/Mill Road, Colchester"], "03k15": [51.90887, 0.89974, "A134 Northern App Road/Via Urbis Romaine, Colchester"], "03k17": [51.888, 0.918, "Brook Street, Colchester"], "05k02": [51.75534, 0.11174, "Southern Way, Harlow"], "06k01": [51.7483, 0.144, "M11 J7 north, Harlow"], "06k02": [51.7477, 0.1445, "M11 J7 south, Harlow"], "11k02": [51.57718, 0.59846, "A127 Rayleigh Weir, Rayleigh"], "11k03": [51.589, 0.565, "A127 Rawreth, Rayleigh"], "11k04": [51.58861, 0.56824, "Fairglen Interchange N, Rayleigh"], "13k01": [51.57486, 0.59744, "A129 Rayleigh Road/Stadium Way, Rayleigh"], "12K01": [51.4905, 0.27, "M25 J31 East (A1306, Thurrock"], "12K03": [51.49502, 0.31795, "A1306 Treacle Mine roundabout West, Thurrock"], "12K04": [51.49502, 0.31795, "A1012 Treacle Mine roundabout North, Thurrock"], "12K05": [51.4942, 0.3184, "A1013 Treacle Mine/Lodge Lane, Thurrock"], "07k03": [51.709, 0.439, "Three Mile Hill A414/A12, Chelmsford"], "07k21": [51.716, 0.581, "A414 Main Road W of Eves Corner, Danbury"], "07k22": [51.7155, 0.582, "Mayes Lane S of Eves Corner, Danbury"], "07k23": [51.7165, 0.5822, "Little Baddow Road N of Eves Corner, Danbury"], "12K02": [51.49, 0.268, "M25 J31 West (Stonehouse Lane/A1306), Thurrock"]}')

@adapter
def uk_essex():
    """Essex Highways (county council) CCTV stills."""
    t = text("https://www.essexhighways.org/interactive-maps-and-live-travel-information/traffic-cameras-and-car-parks/cctv")
    return [row(ESSEX_POS[i][0], ESSEX_POS[i][1], "s", 120, "essex-highways", "GB", ESSEX_POS[i][2], f"https://cctv.essexhighways.org/{i}.jpg")
            for i in dict.fromkeys(re.findall(r"cctv\.essexhighways\.org/(\w+)\.jpg", t)) if i in ESSEX_POS]

@adapter
def de_dwd():
    """German weather service (DWD open data, credit "Quelle: Deutscher Wetterdienst"): sky cameras at its stations, every 10 minutes."""
    pos = {"Hamburg-SO": (53.5466, 9.9672), "Hamburg-SW": (53.5466, 9.9666), "Hohenpeissenberg-S": (47.8009, 11.0108), "Lindenberg-NNE": (52.2085, 14.1180), "Offenbach-O": (50.1026, 8.7485), "Offenbach-W": (50.1026, 8.7478),
           "Schmuecke-SW": (50.6546, 10.7693), "Warnemuende-NW": (54.1803, 12.0808), "Wasserkuppe-SW": (50.4973, 9.9428)}
    t = text("https://opendata.dwd.de/weather/webcam/")
    return [row(la, ln, "s^beach_nature", 600, "dwd", "DE", n.replace("-", " "), f"https://opendata.dwd.de/weather/webcam/{n}/{n}_latest_1200.jpg") for n, (la, ln) in pos.items() if f'"{n}/"' in t]

@adapter
def it_fvg():
    """ARPA FVG - OSMER, weather office of Friuli Venezia Giulia (CC BY 4.0): its webcam list for the region and its neighbours (AT, SI, HR), own copies (WebP).
    The motorway views of Alto Adriatico are left to it_infoviaggiando."""
    out = []
    for c in getjson("https://www.meteo.fvg.it/ajax/webcamList.php"):
        if not c.get("local_url") or "infoviaggiando" in (c.get("url") or ""): continue
        la, ln = float(c["lat"]), float(c["lon"])
        out.append(row(la, ln, "s^beach_nature", 600, "arpa-fvg", cc_of(la, ln) or "IT", c["nome"], "https://www.meteo.fvg.it/" + c["local_url"]))
    return out

@adapter
def pt_madeira():
    """netmadeira.com: the operator's webcams of Madeira, as the frame it offers to other sites ("Webcams da Madeira no seu site")."""
    t = text("https://www.netmadeira.com/webcams-madeira/mapa"); i = t.index("markers_info = ") + 15
    return [row(c["lat"], c["lng"], "p^beach_nature", 300, "netmadeira", "PT", c["name"], "https:" + re.search(r'src="([^"]+)"', c["image"]).group(1))
            for c in json.JSONDecoder().raw_decode(t[i:])[0] if c.get("lat")]

@adapter
def lt_eismoinfo():
    """Via Lietuva (eismoinfo.lt): national road weather and traffic cameras, coordinates in LKS94 (EPSG:3346)."""
    import math
    def lks94_to_wgs84(x, y):
        a, f, k0, lon0, fe = 6378137.0, 1 / 298.257222101, 0.9998, math.radians(24.0), 500000.0
        e2 = 2 * f - f * f; ep = e2 / (1 - e2); e1 = (1 - math.sqrt(1 - e2)) / (1 + math.sqrt(1 - e2))
        mu = (y / k0) / (a * (1 - e2 / 4 - 3 * e2 ** 2 / 64 - 5 * e2 ** 3 / 256))
        p = mu + (3 * e1 / 2 - 27 * e1 ** 3 / 32) * math.sin(2 * mu) + (21 * e1 ** 2 / 16 - 55 * e1 ** 4 / 32) * math.sin(4 * mu) + (151 * e1 ** 3 / 96) * math.sin(6 * mu) + (1097 * e1 ** 4 / 512) * math.sin(8 * mu)
        s, c, t = math.sin(p), math.cos(p), math.tan(p)
        n = a / math.sqrt(1 - e2 * s * s); r = a * (1 - e2) / (1 - e2 * s * s) ** 1.5
        t2, cc, d = t * t, ep * c * c, (x - fe) / (n * k0)
        la = p - (n * t / r) * (d ** 2 / 2 - (5 + 3 * t2 + 10 * cc - 4 * cc ** 2 - 9 * ep) * d ** 4 / 24 + (61 + 90 * t2 + 298 * cc + 45 * t2 ** 2 - 252 * ep - 3 * cc ** 2) * d ** 6 / 720)
        lo = lon0 + (d - (1 + 2 * t2 + cc) * d ** 3 / 6 + (5 - 2 * cc + 28 * t2 - 3 * cc ** 2 + 8 * ep + 24 * t2 ** 2) * d ** 5 / 120) / c
        return math.degrees(la), math.degrees(lo)
    out = []
    for c in getjson("https://eismoinfo.lt/eismoinfo-backend/camera-info-table"):
        img = c.get("image") or ""
        x, y = c.get("x"), c.get("y")
        if not img.startswith("https://") or x is None or y is None: continue
        la, ln = lks94_to_wgs84(float(x), float(y))
        if not (53.5 <= la <= 56.6 and 20.8 <= ln <= 27.0): continue
        name = clean(c.get("name") or f"{c.get('roadNr', '')} {c.get('roadName', '')}")
        out.append(row(la, ln, "s", 120, "eismoinfo-lt", "LT", name, img))
    return out

@adapter
def fr_grandlyon():
    """Metropole de Lyon (data.grandlyon.com, Licence Ouverte 2.0): CRITER road cameras via WFS GeoJSON."""
    u = ("https://data.grandlyon.com/geoserver/metropole-de-lyon/ows?SERVICE=WFS&VERSION=2.0.0"
         "&request=GetFeature&typename=metropole-de-lyon:pvo_patrimoine_voirie.pvocameracriter"
         "&outputFormat=application/json&SRSNAME=EPSG:4326")
    out = []
    for p, la, ln in geojson_points(getjson(u)):
        img = (p.get("url") or "").strip()
        if not img.startswith("https://"): continue
        parts = [clean(p.get("libellelong") or ""), clean(p.get("nom") or "")]
        name = " - ".join(dict.fromkeys(x for x in parts if x))
        out.append(row(la, ln, "s", 60, "grandlyon", "FR", name or "Lyon", img))
    return out

def main():
    if len(sys.argv) < 2 or sys.argv[1] == "list": print("\n".join(ADAPTERS)); return
    for n in (list(ADAPTERS) if sys.argv[2:] == ["all"] else sys.argv[2:]):
        try: got = ADAPTERS[n]()
        except Exception as e: print(n, "FAILED", repr(e)[:200]); continue
        for source, rows in (got if isinstance(got, dict) else {n: got}).items(): print(source, write_rows(EXTRA, source + ".europe", rows), flush=True)

if __name__ == "__main__": main()
