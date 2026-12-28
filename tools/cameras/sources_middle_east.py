"""More adapters, for the Middle East, North Africa, the Caucasus, Central and South Asia: the same rows as sources.py, `{source: rows}` from each.

  python3 sources_middle_east.py list
  python3 sources_middle_east.py run NAME [NAME...]     # writes extra/<source>.middle_east.tsv
  python3 sources_middle_east.py run all

Where an operator gives no position, it is the named place in OpenStreetMap ((c) OpenStreetMap contributors, ODbL); cameras that share one place
are set 33 m apart, so they stay separate pins.
"""
import collections, html, json, os, re, sys
from lib import get, getjson, row, write_rows

HERE = os.path.dirname(os.path.abspath(__file__))
EXTRA = os.path.join(HERE, "extra")
ADAPTERS = {}
def adapter(f): ADAPTERS[f.__name__] = f; return f

def text(url, **kw):
    st, ct, b, _ = get(url, **kw)
    if st != 200: raise RuntimeError(f"{url} -> {st} {b[:100]!r}")
    return html.unescape(b.decode("utf-8", "replace")).replace("\\/", "/").replace('\\"', '"')

class Spread:
    """Rows of one source; a second camera at the same position moves 0.0003 degrees (33 m) north, a third 66 m, ..."""
    def __init__(self, src, cc): self.src, self.cc, self.n, self.rows = src, cc, collections.Counter(), []
    def add(self, la, ln, kind, refresh, name, url, src=None):
        k = (round(float(la), 4), round(float(ln), 4)); i = self.n[k]; self.n[k] += 1
        self.rows.append(row(float(la) + 0.0003 * i, ln, kind, refresh, src or self.src, self.cc, name, url))

# ---- Iraq ---------------------------------------------------------------------------------------------------------------------
@adapter
def iraq_shrines():
    """The shrines' own broadcasts. Karbala (Abbas shrine): HLS of alkafeel.net. The others show a YouTube broadcast on their own live page."""
    t = text("https://home.alkafeel.net/livestreams?lang=ar")
    hls = re.search(r"https://stream\.alkafeel\.net/live/[\w-]+/playlist\.m3u8", t).group(0)
    s = Spread("iraq-shrines", "IQ")
    s.add(32.61717, 44.03614, "h^other", 30, "Al-Abbas Holy Shrine, Karbala", hls)
    s.add(32.61640, 44.03240, "p^other", 60, "Imam Hussain Holy Shrine, Karbala", "https://imamhussain.org/english/live")
    s.add(31.99606, 44.31471, "p^other", 60, "Imam Ali Holy Shrine, Najaf", "https://www.imamali.net/?id=326&sec=live")
    s.add(33.38000, 44.33800, "p^other", 60, "Al-Kadhimiya Holy Shrine, Baghdad", "https://www.aljawadain.org/live")
    return {s.src: s.rows}

# ---- Kyrgyzstan ---------------------------------------------------------------------------------------------------------------
KT = {"camera25": (42.87607, 74.60368, "Ala-Too Square east, Bishkek"), "camera27": (42.87607, 74.60368, "Ala-Too Square, Bishkek"), "camera24": (42.8747, 74.6050, "Bishkek city"),
      "camera28": (42.8780, 74.6110, "Bishkek panorama"), "camera33": (42.8773, 74.60016, "Government House, Bishkek"), "camera35": (42.8768, 74.6115, "Kyrgyztelecom, Chuy Avenue, Bishkek"),
      "camera41": (42.56240, 74.48340, "Ala-Archa gorge"), "camera37": (42.57914, 75.80447, "Boom Gorge, Bishkek - Balykchy road"), "camera36": (42.74643, 75.25008, "Burana Tower"),
      "camera42": (42.66309, 77.18754, "Bosteri, Issyk-Kul"), "camera16": (42.45705, 76.19625, "Green City beach, Balykchy"), "camera39": (42.78953, 79.19208, "Karkyra valley"),
      "camera21": (42.73365, 78.35941, "Tyup"), "camera12": (42.49174, 78.39686, "Karakol"), "camera19": (42.11413, 76.9962, "Bokonbaevo"), "camera18": (40.06119, 70.8201, "Batken"),
      "camera22": (42.52199, 72.24769, "Talas"), "camera13": (42.20895, 75.62953, "Kochkor"), "camera14": (41.4286, 75.99763, "Naryn"), "camera30": (40.92088, 73.00194, "Manas (Jalal-Abad)"),
      "camera11": (41.33725, 72.92873, "Arslanbob"), "camera15": (40.52939, 72.78362, "Sulaiman-Too, Osh"), "camera23": (40.51727, 72.80499, "Osh"), "camera26": (42.72553, 74.57181, "Tash-Dobo (Vorontsovka)")}
@adapter
def kg_kyrgyztelecom():
    """online.kt.kg, the national operator's public camera page: open HLS. An id missing from KT is a new camera without a position."""
    s = Spread("kyrgyztelecom", "KG")
    for c in json.loads(text("https://online.kt.kg/gen/cameras"))["cameras"]:
        i = c["stream"].rsplit("/", 1)[-1].split(".")[0]
        if i in KT: s.add(*KT[i][:2], "h^city_street", 15, KT[i][2], c["stream"])
        else: print("  no position for", i, c["name"])
    return {s.src: s.rows}
@adapter
def kg_elcat():
    """kg.camera (ElCat): squares, town entries, the Too-Ashuu tunnel; positions, names and HLS in the page."""
    s = Spread("elcat-kg", "KG"); road = ("Too-Ashu", "Suusamyr", "Vezd", "Balykchi", "Kemin")
    for u, la, ln, n in dict((m[0], m) for m in re.findall(r'data-src="([^"]+m3u8)"[^>]*data-lat="([\d.]+)"[^>]*data-lon="([\d.]+)".*?class="video-title">([^<]+)<', text("https://kg.camera/en"), re.S)).values():
        s.add(la, ln, "h" if any(r in u for r in road) else "h^city_street", 15, n, u)
    return {s.src: s.rows}
@adapter
def kg_saima():
    s = Spread("saima-kg", "KG"); s.add(42.87545, 74.60368, "h^city_street", 15, "Ala-Too Square, Saima Live", "https://live.saimanet.kg/hls-cam/alatoo.m3u8")
    return {s.src: s.rows}

# ---- Turkey -------------------------------------------------------------------------------------------------------------------
KM = {"belediye": (37.57678, 36.92691), "belediye2": (37.57678, 36.92691), "bogazici": (37.58127, 36.92751), "cocukyuvasi": (37.58127, 36.92751), "drmustafa": (37.58127, 36.92751),
      "drmustafa2": (37.58127, 36.92751), "pekeller": (37.58127, 36.92751), "kale": (37.58718, 36.92539), "kapalicarsi1": (37.58326, 36.92761), "kapalicarsi2": (37.58326, 36.92761),
      "malik-ejder": (37.5643, 36.89813), "mehmetakif": (37.58583, 36.92235), "necipfazil": (37.58924, 36.89671), "selale": (37.57677, 36.93081), "tavsantepe": (37.58127, 36.92751),
      "tevfikkadioglu": (37.58171, 36.94562), "terasdogu": (37.58718, 36.92539), "terasbati": (37.58718, 36.92539), "tekir": (37.88332, 36.62108), "ulucami": (37.58452, 36.92705),
      "yedikuyular": (37.64655, 37.04058), "yedikuyularzirve": (37.64655, 37.04058), "afsin": (38.24385, 36.91529), "andirin": (37.57502, 36.35525), "caglayan-cerit": (37.74997, 37.29278),
      "ekinozu": (38.06067, 37.18941), "elbistan-meydan": (38.20223, 37.1903), "elbistanbattalgazi": (38.20895, 37.18722), "goksun": (38.02131, 36.49456), "nurhak": (37.96615, 37.44219),
      "turkoglu": (37.37542, 36.86197)}
@adapter
def tr_kahramanmaras():
    """Kahramanmaras metropolitan municipality, junctions and district squares, open HLS."""
    s = Spread("kahramanmaras", "TR")
    for u, i, n in re.findall(r'data-stream="([^"]*/([\w-]+)\.stream[^"]*)"\s*data-title="([^"]*)"', text("https://kamera.kahramanmaras.bel.tr/")):
        if i in KM: s.add(*KM[i], "h" if "avşa" in n or "ulvar" in n else "h^beach_nature" if "yedikuyular" in i or i == "tekir" else "h^city_street", 15, n + ("" if n.startswith(("Afşin", "Andır", "Çağ", "Ekin", "Elb", "Göks", "Nur", "Türk")) else ", Kahramanmaraş"), u)
        else: print("  no position for", i, n)
    dead = ("caglayan-cerit", "elbistanbattalgazi")  # no stream on 2026-12-22
    return {s.src: [r for r in s.rows if not any(d in r for d in dead)]}
ULUDAG = {"uludag-beceren-pisti": (40.10458, 29.13239), "uludag-alkoclar": (40.10068, 29.1329), "uludag-karinna": (40.11881, 29.14088), "uludag-agaoglu-gondola": (40.1032, 29.1290), "uludag-kirkgozler": (40.10449, 29.14817),
          "uludag-maden": (40.10163, 29.16234), "uludag-cennetkaya": (40.09903, 29.13572), "uludag-kusaklikaya": (40.09562, 29.14241), "uludag-fahri-telesiyej": (40.10397, 29.1271), "uludag-tutyeli-alt": (40.0975, 29.1370),
          "uludag-italyan-pisti": (40.1010, 29.1310), "uludag-tutyeli-vadi": (40.0953, 29.13993), "uludag-yazici-pist": (40.10461, 29.13335), "uludag-agaoglu-belvu": (40.1027, 29.1281), "uludag-monte-baia": (40.10679, 29.14763)}
@adapter
def tr_uludag():
    """uludaginfo.com, the resort's own webcam page, open HLS; only cameras the page itself reports as on air."""
    s = Spread("uludag", "TR")
    for i, u, on in re.findall(r'"slug":"(uludag-[\w-]+)","streamUrl":"([^"]+m3u8)","streamTokenUrl":"[^"]*","streamOnline":(\w+)', text("https://www.uludaginfo.com/tr/webcam")):
        if i in ULUDAG and on == "true": s.add(*ULUDAG[i], "h^beach_nature", 15, "Uludağ " + i[7:].replace("-", " ").title(), u)
    return {s.src: s.rows}
ORDU = {"Boztepe": (40.9873, 37.87123), "Çambaşı": (40.62941, 37.93602), "Durugöl Tabiat Parkı": (40.98016, 37.92766), "Mesudiye": (40.46356, 37.77357), "Perşembe": (41.06695, 37.77363), "Ulubey": (40.87303, 37.75854),
        "Ünye": (41.13114, 37.28621), "Ordu Büyükşehir Belediyesi": (40.98552, 37.88059)}
@adapter
def tr_ordu():
    s = Spread("ordu", "TR")
    for a, n, d, i in re.findall(r"\['([^']*)','([^']*)','([^']*)','[^']*','[^']*','[^']*','([0-9a-f-]{36})'\]", text("https://www.ordu.bel.tr/sehirkameralari.html")):
        if a in ORDU: s.add(*ORDU[a], "h^city_street", 15, n + ", Ordu", f"https://broadcast.orbel.com.tr/memfs/{i}.m3u8")
    return {s.src: s.rows}
@adapter
def tr_nevsehir():
    s = Spread("nevsehir", "TR")
    for k, n in re.findall(r'data-key="([^"]*)"[^>]*data-name="([^"]*)"', text("https://belsis.nevsehir.bel.tr/kameracanli/canli")):
        s.add(*((38.61989, 34.71301) if "Kaya" in n else (38.6247, 34.7142)), "h^city_street", 15, n + ", Nevşehir", f"https://belsis.nevsehir.bel.tr/hls/live/{k}/index.m3u8")
    return {s.src: s.rows}
@adapter
def tr_single_hls():
    """Cities with a handful of open HLS cameras. Denizli's page lists its cameras through a script; the three stream names were read from the open page."""
    d = "https://yayin.denizli.bel.tr/canliyayin/%s.stream/playlist.m3u8"
    s = Spread("denizli", "TR"); s.add(37.3040, 29.1930, "h^beach_nature", 15, "Denizli Ski Centre, M2 top station", d % "dbbBozdagUst"); s.add(37.31309, 29.19047, "h^beach_nature", 15, "Denizli Ski Centre, M1 base station", d % "dbbBozdag")
    s.add(37.71462, 29.13735, "h^beach_nature", 15, "Denizli cable car", d % "dbbTeleferik")
    k = Spread("kastamonu", "TR"); k.add(41.37477, 33.76968, "h^city_street", 15, "Kastamonu city camera", "https://kamera.kastamonu.bel.tr/hls/toklu.m3u8")
    e = Spread("erzincan", "TR"); e.add(39.7464, 39.4914, "h^city_street", 15, "Dörtyol Square, Erzincan", "https://takip.erzincan.bel.tr:8095/canliyayin/canli/stream.m3u8")
    c = Spread("kabaduz", "TR")
    for i in range(1, 15): c.add(40.63525 + 0.0006 * (i % 4), 37.9458 - 0.0008 * (i // 4), "h^beach_nature", 15, f"Çambaşı plateau, camera {i}", f"https://kamera.kabaduz.bel.tr/canli/kamera{i}/stream.m3u8")
    b = Spread("enka-istanbul", "TR"); b.add(41.05758, 29.01693, "s^city_street", 60, "Bosphorus Bridge from the ENKA building, Istanbul", "http://w.enka.com/camhd/cam1/c.jpg")
    r = Spread("resadiye", "TR"); r.add(40.42966, 37.37442, "h^city_street", 15, "Reşadiye, Tokat", "https://resadiye.mrlife.xyz/out.m3u8")
    return {x.src: x.rows for x in (s, k, e, c, b, r)}
AFYON = {"zafer-meydani": (38.75768, 30.53889, "Zafer Square, Afyon"), "park-afyon-kavsagi": (38.75493, 30.5552, "Park Afyon junction"), "pasa-camii": (38.77315, 30.50669, "Paşa Mosque, Afyon"),
         "akarcay-1": (38.76797, 30.56254, "Akarçay 1, Afyon"), "akarcay-2": (38.76797, 30.56254, "Akarçay 2, Afyon"), "akarcay-iskele": (38.76797, 30.56254, "Akarçay pier, Afyon")}  # 4 more in the list gave no picture on 2026-12-22
@adapter
def tr_operator_pages():
    """Cameras an operator shows only through its own player page (kind p): Afyon, Kayseri-Erciyes, and small towns that embed a public rtsp.me player."""
    a = Spread("afyon", "TR"); have = set(re.findall(r'data-slug="([\w-]+)"|camera=([\w-]+)', text("https://yayinsistemi.com/playlist.php?p=liste-3b61aed2b3d3"))); have = {x or y for x, y in have}
    for i, (la, ln, n) in AFYON.items():
        if i in have: a.add(la, ln, "p^city_street", 30, n, f"https://yayinsistemi.com/embed.php?camera={i}&list=liste-3b61aed2b3d3")
    k = Spread("kayseri", "TR")
    for i in dict.fromkeys(re.findall(r'"/kamera/([\w-]+)"', text("https://izle.kayseri.bel.tr/"))):
        if i != "erciyes-tekir-otopark": k.add(38.54126, 35.52832, "p^beach_nature", 30, i.replace("-", " ").title(), "https://izle.kayseri.bel.tr/kamera/" + i)
    t = Spread("tr-towns", "TR")
    for la, ln, n, u in TOWNS: t.add(la, ln, "p^city_street", 30, n, u)
    return {x.src: x.rows for x in (a, k, t)}
TOWNS = [(38.39409, 34.34605, "Gülağaç, Aksaray", "https://rtsp.me/embed/QZkttnis/"), (40.95373, 39.93259, "Arsin, Trabzon", "https://www.arsin.bel.tr/SehirKameralari"),
         (41.08258, 39.37849, "Çarşıbaşı, Trabzon", "https://www.carsibasi.bel.tr/Sayfa/13/canli-yayin"), (40.74786, 40.24204, "Çaykara, Trabzon", "https://www.caykara.bel.tr/Sayfa/13/canli-yayin"),
         (40.88917, 40.36805, "Hayrat, Trabzon", "https://www.hayrat.bel.tr/Sayfa/1/canli-yayin"), (40.94181, 39.19384, "Şalpazarı, Trabzon", "https://www.salpazari.bel.tr/Sayfa/24/canli-yayin")]

# ---- Cyprus, Azerbaijan, Georgia ------------------------------------------------------------------------------------------------
@adapter
def cy_paralies():
    """ParaliesLive, municipality of Paralimni - Deryneia: one public page with a live player per beach. Only the page address is used."""
    s = Spread("paralimni-beaches", "CY")
    for i in sorted(set(re.findall(r'href="/streams/([\w-]+)"', text("https://paralieslive.com/")))):
        if i.startswith(("glyfades", "potami", "vrysoudia")): continue  # no picture on 2026-12-22
        t = text("https://paralieslive.com/streams/" + i); m = re.search(r'"latitude":([\d.]+),"longitude":([\d.]+)', t); n = re.search(r"<title>(.*?) Live Cam - Camera (\d)", t)
        if m and n: s.add(m.group(1), m.group(2), "p^beach_nature", 30, n.group(1) + (" 2" if n.group(2) == "2" else "") + ", Paralimni", "https://paralieslive.com/streams/" + i)
    return {s.src: s.rows}
@adapter
def az_resorts():
    s = Spread("az-resorts", "AZ")
    for la, ln, n, u in ((41.00638, 47.88005, "Tufandag resort, Gabala cafe", "https://rtsp.me/embed/aa4FDYRT"), (41.04393, 47.88539, "Tufandag resort, Duruja", "https://rtsp.me/embed/brEDEbat/")):
        s.add(la, ln, "p^beach_nature", 30, n, u)
    # Shahdag (shahdag.panomax.com, 5 views) stays out: its newest pictures were eight days old on 2026-12-22
    return {s.src: s.rows}
@adapter
def ge_gudauri():
    """Mountain Trails Agency (state company) camera pictures, linked by gudauri.com; Hotel Carpe Diem's own camera."""
    s = Spread("gudauri", "GE")
    for i, la, ln, n in ((1, 42.4752, 44.48933, "Gudauri, Soliko lift"), (2, 42.48177, 44.49317, "New Gudauri, Goodaura G2"), (6, 42.49028, 44.49876, "Gudauri, Vitamin cafe"), (9, 42.49334, 44.50169, "Gudauri, Kudebi lift")):
        s.add(la, ln, "s^beach_nature", 60, n, f"https://mta.ski/webcams/camera{i}.jpg")
    s.add(42.4709, 44.48482, "p^beach_nature", 30, "Hotel Carpe Diem, Gudauri", "https://g2.ipcamlive.com/player/player.php?alias=5df6407e5ca46&autoplay=1&mute=1")
    return {s.src: s.rows}

# ---- Saudi Arabia, Iran, Egypt ---------------------------------------------------------------------------------------------------
@adapter
def sa_haramain():
    """The two state channels that show the Kaaba and the Prophet's Mosque around the clock."""
    s = Spread("sa-haramain", "SA")
    s.add(21.42250, 39.82620, "h^other", 30, "Makkah, the Grand Mosque (Saudi Quran TV)", "https://win.holol.com/live/quran/playlist.m3u8")
    s.add(24.46720, 39.61120, "h^other", 30, "Madinah, the Prophet's Mosque (Saudi Sunnah TV)", "https://win.holol.com/live/sunnah/playlist.m3u8")
    return {s.src: s.rows}
@adapter
def ir_qom():
    """Fatima Masumeh shrine, Qom: the broadcasts embedded in the shrine's live page (tekye.net carries them)."""
    s = Spread("qom-shrine", "IR")
    e = re.search(r"https://tekye\.net/live/embed/\d+", text("https://amfm.ir/live/")).group(0)  # the page's second embed carries the same picture
    m = re.search(r"https://media\.tekye\.net/play/\w+\.m3u8", text(e).replace("\\u002F", "/"))
    s.add(34.64170, 50.87900, "h^other", 30, "Fatima Masumeh Shrine, Qom", m.group(0))
    return {s.src: s.rows}
@adapter
def eg_redsea():
    s = Spread("eg-redsea", "EG")
    s.add(25.32516, 34.74337, "s^beach_nature", 60, "Marsa Alam, El Naaba beach, Tommy Friedl", "https://tommy-friedl.de/webcam.jpg")
    # Dahab (webcam.harry-nass.com) and Hurghada (james-mac.com) stay out: their pictures have stood still since June 2026
    s.add(27.43631, 33.65673, "p^beach_nature", 30, "El Gouna, Makani Beach Club", "https://g2.ipcamlive.com/player/player.php?alias=60cb1d6db5a51&autoplay=1&mute=1")
    return {s.src: s.rows}

# ---- Kazakhstan, Uzbekistan, India, Maldives, Morocco ---------------------------------------------------------------------------
@adapter
def kz_oi_qaragai():
    """Oi-Qaragai mountain resort above Almaty: the resort's own list of its public ipcamlive players."""
    s = Spread("oi-qaragai", "KZ")
    for c in getjson("https://api.oiqaragai.com/content-service/live-videos?locale=en"):
        if "Ugusha" in c["title"] or "Sky Swing" in c["title"]: continue  # the children's centre; no picture on 2026-12-22
        s.add(43.2231, 77.14871, "p^beach_nature", 30, "Oi-Qaragai, " + c["title"], c["videoUrl"] + "&autoplay=1&mute=1")
    return {s.src: s.rows}
@adapter
def uz_amirsoy():
    """Amirsoy resort, Tashkent region: the resort's public ipeye players."""
    s = Spread("amirsoy", "UZ"); t = text("https://amirsoy.com/en/webcams").replace("\\u0026", "&")
    for d, n in zip(dict.fromkeys(re.findall(r"dev=([0-9a-f]{32})", t)), ("parking", "summit north", "resort base", "summit south")):
        s.add(41.48652, 69.94069, "p^beach_nature", 30, "Amirsoy, " + n, f"https://ipeye.ru/ipeye_service/api/iframe.php?iframe_player=1&dev={d}&autoplay=1&archive=0")
    return {s.src: s.rows}
@adapter
def in_dagdusheth():
    s = Spread("dagdusheth", "IN"); s.add(18.51640, 73.85600, "h^other", 30, "Dagdusheth Halwai Ganpati Temple, Pune", "https://dagdusheth2.shemaroo.com/Dagdusheth_Ganpati/Stream1/playlist.m3u8")
    return {s.src: s.rows}
@adapter
def mv_kuredu():
    s = Spread("kuredu", "MV"); s.add(5.54791, 73.46504, "s^beach_nature", 60, "Kuredu Island, water sports beach", "https://www.maldiveswebcams.com/kuredu/kuredu-ows/LiveImage.jpg")
    return {s.src: s.rows}
@adapter
def ma_surf():
    """Atlantic coast cameras of the surf stations, shown by skaping.com (a new clip every few minutes)."""
    s = Spread("ma-surf", "MA")
    for la, ln, n, u in ((30.5840, -9.7540, "Paradis Plage, Taghazout", "taghazout/paradis-plage"), (31.50995, -9.76705, "Ocean Vagabond, Essaouira", "ocean-vagabond/essaouira")):  # its Dakhla address shows the Essaouira camera
        s.add(la, ln, "p^beach_nature", 300, n, "https://www.skaping.com/" + u)
    return {s.src: s.rows}

def main():
    if len(sys.argv) < 2 or sys.argv[1] == "list": print("\n".join(ADAPTERS)); return
    for n in (list(ADAPTERS) if sys.argv[2:] == ["all"] else sys.argv[2:]):
        try: got = ADAPTERS[n]()
        except Exception as e: print(n, "FAILED", repr(e)[:200]); continue
        for source, rows in (got if isinstance(got, dict) else {n: got}).items(): print(source, write_rows(EXTRA, source + ".middle_east", rows), flush=True)

if __name__ == "__main__": main()
