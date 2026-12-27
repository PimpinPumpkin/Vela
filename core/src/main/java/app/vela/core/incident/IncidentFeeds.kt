package app.vela.core.incident

import app.vela.core.data.OpenServiceDials

/**
 * The catalog of keyless road-incident feeds, one entry per official source. A feed lists the URLs to fetch for a
 * map view and which parser reads each reply. CityAlert ([cityAlertUrl]) republishes other sources, so it is not in the
 * catalog, and the map does not ask it.
 */
object IncidentFeeds {
    enum class Format { WZDX, OPEN511, DIGITRAFFIC, TFL, NSW, NZTA, CASTLE, DATEX, QUEBEC, SA, NT, WA, UTIC, CALGARY, AUTOBAHN, HONG_KONG }

    class Feed(
        val id: String,
        val format: Format,
        /** Rough extent of the feed's coverage; a view outside it never asks. */
        val box: IncidentBox,
        /** Fixed URLs, or for [Format.CASTLE] the layer names appended to `https://<id>/map/mapIcons/`. */
        val urls: List<String>,
        /** Statewide feeds have no area filter, so they are cached whole for [ttlMs]. */
        val ttlMs: Long = 5 * 60_000L,
    ) {
        /** The URL list for [view]: Open511 takes the view as a bbox; UTIC takes it too but only when
         *  small (a nationwide box times out, so a wide view asks nothing). An address the remote settings
         *  moved or stopped (`openDataUrls`) comes out moved or not at all. */
        fun urlsFor(view: IncidentBox): List<String> = compiled(view).mapNotNull { OpenServiceDials.openDataUrl(it) }

        private fun compiled(view: IncidentBox): List<String> = when (format) {
            Format.CASTLE -> urls.map { "https://$id/map/mapIcons/$it" }
            Format.OPEN511 -> listOf("${urls[0]}&bbox=${view.west},${view.south},${view.east},${view.north}")
            Format.UTIC -> if (view.north - view.south > 1.0 || view.east - view.west > 1.0) emptyList()
                else listOf("${urls[0]}?min_x=${view.west}&min_y=${view.south}&max_x=${view.east}&max_y=${view.north}&accident_gubun=${UTIC_ALL}&hideDamagedRoad=")
            Format.AUTOBAHN -> Autobahn.urls(urls[0], view)
            else -> urls
        }
    }

    private fun box(s: Double, w: Double, n: Double, e: Double) = IncidentBox(s, w, n, e)
    private fun wz(id: String, url: String, b: IncidentBox) = Feed(id, Format.WZDX, b, listOf(url))
    private fun castle(host: String, b: IncidentBox, vararg layers: String) = Feed(host, Format.CASTLE, b, layers.toList(), ttlMs = 3 * 60_000L)

    /** UTIC's incident query wants every category at every grade (the site's own default selection). */
    private val UTIC_ALL = java.net.URLEncoder.encode(
        """{"사고":"A0401,A0402","공사":"A0401,A0402","행사":"A0401,A0402","기상":"A0401,A0402","통제":"A0401,A0402","재난":"A0401,A0402"}""",
        "UTF-8",
    )

    val all: List<Feed> = listOf(
        // Canada
        Feed("drivebc.ca", Format.OPEN511, box(48.2, -139.1, 60.0, -114.0), listOf("https://api.open511.gov.bc.ca/events?format=json&status=ACTIVE&limit=500"), ttlMs = 2 * 60_000L),
        Feed("transports.gouv.qc.ca", Format.QUEBEC, box(45.0, -79.8, 62.6, -57.1), listOf(
            "https://ws.mapserver.transports.gouv.qc.ca/swtq?service=wfs&version=2.0.0&request=getfeature&typename=ms:evenements&srsname=EPSG:4326&outputformat=geojson",
            "https://ws.mapserver.transports.gouv.qc.ca/swtq?service=wfs&version=2.0.0&request=getfeature&typename=ms:chantiers_mtmdet&srsname=EPSG:4326&outputformat=geojson",
        ), ttlMs = 3 * 60_000L),
        castle("511on.ca", box(41.6, -95.2, 56.9, -74.3), "Incidents", "Closures", "ConstructionClosures", "CurrentRoadwork"),
        castle("511.alberta.ca", box(49.0, -120.0, 60.0, -110.0), "Incidents", "Closures", "Construction", "WeatherIncidents", "WeatherAlerts", "WindWarnings"),
        castle("www.manitoba511.ca", box(48.9, -102.1, 60.1, -88.9), "Incidents", "Closures", "Construction"),
        castle("hotline.gov.sk.ca", box(48.9, -110.1, 60.1, -101.3), "Incidents", "Closures", "Construction"),
        castle("511.gnb.ca", box(44.5, -69.1, 48.1, -63.7), "Incidents", "Closures", "Construction"),
        castle("511.novascotia.ca", box(43.3, -66.5, 47.1, -59.6), "Incidents", "Closures", "Construction"),
        castle("511.gov.pe.ca", box(45.9, -64.5, 47.1, -61.9), "Incidents", "Closures", "Construction"),
        castle("511nl.ca", box(46.5, -67.9, 60.5, -52.5), "Incidents", "Closures", "Construction"),
        castle("511yukon.ca", box(59.9, -141.1, 69.7, -123.8), "Incidents", "Closures", "Construction"),
        Feed("data.calgary.ca", Format.CALGARY, box(50.80, -114.35, 51.25, -113.85), listOf(
            "https://data.calgary.ca/resource/35ra-9556.json?\$where=modified_dt_utc%20IS%20NOT%20NULL&\$order=modified_dt_utc%20DESC&\$limit=80",
        ), ttlMs = 3 * 60_000L),
        // United States: Castle Rock 511 sites
        castle("511ga.org", box(30.3, -85.7, 35.0, -80.8), "Incidents", "IncidentClosures", "Construction", "ConstructionClosures"),
        castle("fl511.com", box(24.4, -87.7, 31.1, -79.9), "Incidents", "Closures", "RoadConditionIncident"),
        castle("az511.com", box(31.3, -114.9, 37.0, -109.0), "Incidents", "Closures"),
        castle("511pa.com", box(39.7, -80.6, 42.3, -74.7), "MajorRouteIncident", "OtherRouteIncident"),
        castle("511wi.gov", box(42.4, -92.9, 47.1, -86.7), "Incidents", "Closures", "IncidentClosures", "ConstructionClosures", "Construction"),
        castle("511.idaho.gov", box(41.9, -117.3, 49.1, -111.0), "Incidents", "Construction"),
        castle("511.alaska.gov", box(51.0, -180.0, 71.6, -129.9), "Incidents", "Closures", "Construction", "WeatherIncidents"),
        castle("511la.org", box(28.8, -94.1, 33.1, -88.7), "Incidents", "Closures", "Construction"),
        castle("newengland511.org", box(42.6, -73.5, 47.5, -66.9), "Incidents", "IncidentClosures", "ConstructionClosures", "Construction"),
        castle("www.nvroads.com", box(35.0, -120.1, 42.1, -114.0), "Incidents", "Closures", "Construction"),
        castle("udottraffic.utah.gov", box(36.9, -114.1, 42.1, -109.0), "Incidents", "Construction"),
        castle("drivenc.gov", box(33.7, -84.4, 36.6, -75.4), "Incidents", "Closures", "Roadwork", "WeatherIncidents"),
        castle("www.ctroads.org", box(40.9, -73.8, 42.1, -71.7), "Incidents", "Closures", "Construction"),
        // United States: WZDx work-zone feeds (the small ones; those of 1.5 MB and more are left out)
        wz("wzdx-nec", "https://api.dx.ne-compass.com/wzdx-latest/", box(42.6, -73.5, 47.5, -66.9)),
        wz("wzdx-mn", "https://mn.carsprogram.org/carsapi_v1/api/wzdx", box(43.4, -97.3, 49.5, -89.4)),
        wz("wzdx-nd", "https://travelfiles.dot.nd.gov/geojson_nc/wzdx_geojson.json", box(45.9, -104.1, 49.1, -96.5)),
        wz("wzdx-de", "https://wzdx.e-dot.com/del_dot_feed_wzdx_v4.1.geojson", box(38.4, -75.8, 39.9, -75.0)),
        wz("wzdx-ky", "https://storage.googleapis.com/kytc-its-2020-openrecords/public/feeds/WZDx/kytc_wzdx_v4.1.geojson", box(36.5, -89.6, 39.2, -81.9)),
        wz("wzdx-hi", "https://ai.blyncsy.io/wzdx/hidot/feed", box(18.8, -160.3, 22.3, -154.7)),
        wz("wzdx-ms", "https://api.mdottraffic.com/prod/v3/data/wzdx", box(30.1, -91.7, 35.0, -88.1)),
        wz("wzdx-mo", "https://traveler.modot.org/timconfig/feed/desktop/mo_wzdx.json", box(36.0, -95.8, 40.7, -89.1)),
        wz("wzdx-wa", "https://wzdx.wsdot.wa.gov/api/v4/WorkZoneFeed", box(45.5, -124.9, 49.1, -116.9)),
        wz("wzdx-sd", "https://sd.cdn.iteris-atis.com/wzdx/sd_wzdx_v1.geojson", box(42.4, -104.1, 45.95, -96.4)),
        wz("wzdx-md", "https://filter.ritis.org/wzdx_v4.1/mdot.geojson", box(37.9, -79.5, 39.8, -75.0)),
        wz("wzdx-ut", "https://udottraffic.utah.gov/wzdx/udot/v40/data", box(36.99, -114.05, 42.0, -109.04)),
        wz("wzdx-nj", "https://smartworkzones.njit.edu/nj/wzdx", box(38.9, -75.6, 41.4, -73.9)),
        wz("wzdx-ia", "https://iowa-atms.cloud-q-free.com/api/rest/dataprism/wzdx/wzdxfeed", box(40.37, -96.64, 43.5, -90.14)),
        // Europe, Oceania
        Feed("digitraffic.fi", Format.DIGITRAFFIC, box(59.5, 19.0, 70.2, 31.7), listOf("https://tie.digitraffic.fi/api/traffic-message/v1/messages?inactiveHours=0&includeAreaGeometry=false&situationType=TRAFFIC_ANNOUNCEMENT")),
        Feed("tfl.gov.uk", Format.TFL, box(51.28, -0.52, 51.70, 0.34), listOf("https://api.tfl.gov.uk/Road/all/Disruption")),
        Feed("livetraffic.com", Format.NSW, box(-37.6, 140.9, -28.1, 153.7), listOf(
            "https://www.livetraffic.com/traffic/hazards/incident.json",
            "https://www.livetraffic.com/traffic/hazards/roadwork.json",
        )),
        Feed("nzta.govt.nz", Format.NZTA, box(-47.4, 166.0, -34.3, 178.7), listOf("https://trafficnz.info/service/traffic/rest/4/events/all/10")),
        Feed("dit.sa.gov.au", Format.SA, box(-38.1, 129.0, -25.9, 141.0), listOf(
            "https://dit-cms-prod.geohub.sa.gov.au/arcgis/rest/services/TrafficSATime_OpenData/TrafficSATime_OpenData/MapServer/0/query?where=1%3D1&outFields=*&f=geojson",
            "https://dit-cms-prod.geohub.sa.gov.au/arcgis/rest/services/TrafficSATime_OpenData/TrafficSATime_OpenData/MapServer/2/query?where=1%3D1&outFields=*&f=geojson",
        ), ttlMs = 3 * 60_000L),
        Feed("roadreport.nt.gov.au", Format.NT, box(-26.1, 128.9, -10.8, 138.1), listOf("https://roadreport.nt.gov.au/api/Obstruction/GetAll")),
        Feed("mainroads.wa.gov.au", Format.WA, box(-35.3, 112.8, -13.6, 129.1), listOf(
            "https://services2.arcgis.com/cHGEnmsJ165IBJRM/arcgis/rest/services/WebEoc_RoadIncidents/FeatureServer/1/query?where=1%3D1&outFields=Id,Location,IncidentTy,ClosureTyp,TrafficCon,Road&outSR=4326&f=json",
        ), ttlMs = 3 * 60_000L),
        // DATEX II national access points (XML; the NDW files are gzip): NL, ES, FR, LU. Each reply is cached whole, then cut to the view.
        Feed("opendata.ndw.nu", Format.DATEX, box(50.7, 3.3, 53.6, 7.3), listOf(
            "https://opendata.ndw.nu/actueel_beeld.xml.gz",
            "https://opendata.ndw.nu/tijdelijke_verkeersmaatregelen_afsluitingen.xml.gz",
        ), ttlMs = 3 * 60_000L),
        Feed("nap.dgt.es", Format.DATEX, box(27.5, -18.3, 43.9, 4.4), listOf("https://nap.dgt.es/datex2/v3/dgt/SituationPublication/datex2_v37.xml")),
        Feed("bison-fute.gouv.fr", Format.DATEX, box(41.3, -5.2, 51.2, 9.6), listOf("https://tipi.bison-fute.gouv.fr/bison-fute-ouvert/publicationsDIR/Evenementiel-DIR/grt/RRN/content.xml")),
        Feed("cita.lu", Format.DATEX, box(49.4, 5.7, 50.2, 6.6), listOf(
            "https://www.cita.lu/info_trafic/datex/situationrecord",
            "https://www.cita.lu/info_trafic/datex/chantierActuelDatex.xml",
        )),
        // Germany's motorways, one motorway per address, and Flanders' traffic center (DATEX II in Belgian Lambert 72).
        Feed("autobahn.de", Format.AUTOBAHN, box(47.2, 5.8, 55.1, 15.1), listOf("https://verkehr.autobahn.de/o/autobahn")),
        Feed("verkeerscentrum.be", Format.DATEX, box(50.68, 2.53, 51.51, 5.92), listOf("https://www.verkeerscentrum.be/uitwisseling/datex2v3")),
        // Hong Kong: Transport Department special traffic news.
        Feed("td.gov.hk", Format.HONG_KONG, box(22.13, 113.82, 22.58, 114.45), listOf("https://www.td.gov.hk/en/special_news/trafficnews.xml"), ttlMs = 3 * 60_000L),
        // South Korea: UTIC urban traffic center map incidents, keyless, view bbox (small views only).
        Feed("utic.go.kr", Format.UTIC, box(33.0, 124.0, 38.8, 132.0), listOf(
            "https://www.utic.go.kr/tsdms/mapViewIncidentList.do",
        ), ttlMs = 3 * 60_000L),
    )

    /** Feeds whose extent meets [view], with the remote settings' addresses ([moved], SPEC 11) put in. */
    fun covering(view: IncidentBox, moved: Map<String, List<String>> = emptyMap()): List<Feed> =
        all.filter { it.box.intersects(view) }.mapNotNull { f ->
            val urls = moved[f.id] ?: return@mapNotNull f
            if (urls.isEmpty()) null else Feed(f.id, f.format, f.box, urls, f.ttlMs)
        }

    /** One address from the remote settings: an https URL with a host, or a Castle Rock layer name. Null for anything else. */
    fun address(raw: String?): String? {
        val s = raw?.trim() ?: return null
        if (Regex("[A-Za-z]{1,40}").matches(s)) return s
        if (!s.startsWith("https://") || s.length > 500 || !s.all { it.code in 0x21..0x7E }) return null
        return s.takeIf { runCatching { !java.net.URI(it).host.isNullOrBlank() }.getOrDefault(false) }
    }

    /** CityAlert's infrastructure items in [view], read by [IncidentParsers.cityAlert]; null when the remote settings stopped it. */
    fun cityAlertUrl(view: IncidentBox): String? = OpenServiceDials.openDataUrl(
        "https://cityalert.live/api/incidents?bbox=${view.west},${view.south},${view.east},${view.north}&category=infra&format=json&limit=400",
    )
}
