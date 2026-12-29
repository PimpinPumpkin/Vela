package app.vela.core.airport

import java.text.Normalizer
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Which of the registry's airports a place is, and where its numbers come from. Never a guess: a place counts as an
 * airport only when its category says "airport" (or, for a bare map label with no category, its name holds an
 * airport word), its name holds the airport's keyword or code, AND it sits within [MAX_KM] of that airport's
 * reference point. Anything less returns null, so a hotel called "... Airport Inn" or a same-named airport
 * elsewhere never gets another airport's wait.
 */
object AirportIdentity {
    /** One registry airport: IATA code, name keywords (lower-case, accent-free) and the reference point. */
    internal class Entry(val iata: String, val keywords: List<String>, val lat: Double, val lng: Double)

    private val OFFICIAL_ENTRIES: List<Entry> = listOf(
        Entry("YXX", listOf("abbotsford"), 49.0253, -122.3600),
        Entry("YYC", listOf("calgary"), 51.1139, -114.0203),
        Entry("YEG", listOf("edmonton"), 53.3097, -113.5797),
        Entry("YHZ", listOf("halifax", "stanfield"), 44.8808, -63.5086),
        Entry("YHM", listOf("hamilton", "munro"), 43.1736, -79.9350),
        Entry("YLW", listOf("kelowna"), 49.9561, -119.3778),
        Entry("YUL", listOf("montreal", "trudeau"), 45.4706, -73.7408),
        Entry("YOW", listOf("ottawa", "macdonald-cartier"), 45.3225, -75.6692),
        Entry("YQB", listOf("quebec", "jean lesage"), 46.7911, -71.3933),
        Entry("YQR", listOf("regina"), 50.4319, -104.6658),
        Entry("YXE", listOf("saskatoon"), 52.1708, -106.6997),
        Entry("YYT", listOf("st. john's", "st john's", "saint john's"), 47.6186, -52.7519),
        Entry("YYZ", listOf("pearson", "toronto"), 43.6777, -79.6248),
        Entry("YTZ", listOf("billy bishop", "toronto city"), 43.6275, -79.3962),
        Entry("YVR", listOf("vancouver"), 49.1947, -123.1792),
        Entry("YYJ", listOf("victoria"), 48.6469, -123.4258),
        Entry("YWG", listOf("winnipeg", "richardson"), 49.9100, -97.2399),
        Entry("DUB", listOf("dublin"), 53.4264, -6.2499),
        Entry("FRA", listOf("frankfurt"), 50.0379, 8.5622),
        Entry("SLC", listOf("salt lake"), 40.7884, -111.9778),
        Entry("DTW", listOf("detroit"), 42.2124, -83.3534),
        Entry("PDX", listOf("portland"), 45.5898, -122.5951),
        Entry("CLE", listOf("cleveland", "hopkins"), 41.4117, -81.8498),
        Entry("DFW", listOf("dallas", "fort worth"), 32.8998, -97.0403),
        Entry("CVG", listOf("cincinnati", "covington"), 39.0461, -84.6622),
        Entry("PIT", listOf("pittsburgh"), 40.4915, -80.2329),
        Entry("MIA", listOf("miami"), 25.7959, -80.2870),
        Entry("LHR", listOf("heathrow", "london"), 51.4700, -0.4543),
        Entry("IST", listOf("istanbul"), 41.2753, 28.7519),
        Entry("TPE", listOf("taoyuan", "taipei"), 25.0797, 121.2342),
        Entry("JFK", listOf("kennedy", "jfk", "new york"), 40.6413, -73.7781),
        Entry("LGA", listOf("laguardia", "new york"), 40.7769, -73.8740),
        Entry("EWR", listOf("newark"), 40.6895, -74.1745),
        Entry("ICN", listOf("incheon"), 37.4633, 126.4400),
        Entry("GMP", listOf("gimpo"), 37.5583, 126.7906),
        Entry("PUS", listOf("busan", "gimhae"), 35.1795, 128.9380),
        Entry("CJU", listOf("jeju"), 33.5114, 126.4930),
        Entry("ATL", listOf("atlanta", "hartsfield"), 33.6407, -84.4277),
        Entry("LAS", listOf("harry reid", "las vegas"), 36.0840, -115.1537),
        Entry("SFO", listOf("san francisco"), 37.6213, -122.3790),
        Entry("NRT", listOf("narita"), 35.7720, 140.3929),
        Entry("JAX", listOf("jacksonville"), 30.4941, -81.6879),
        Entry("OMA", listOf("omaha", "eppley"), 41.3032, -95.8941),
        Entry("STL", listOf("st louis", "lambert"), 38.7477, -90.3603),
        Entry("BLQ", listOf("bologna", "marconi"), 44.5354, 11.2887),
        Entry("CLT", listOf("charlotte", "douglas"), 35.2140, -80.9431),
        Entry("MCO", listOf("orlando"), 28.4312, -81.3081),
        Entry("IAH", listOf("george bush", "intercontinental", "houston"), 29.9902, -95.3368),
        Entry("HOU", listOf("hobby", "houston"), 29.6454, -95.2789),
        Entry("DCA", listOf("reagan", "national"), 38.8512, -77.0402),
        Entry("IAD", listOf("dulles"), 38.9531, -77.4565),
        Entry("DEN", listOf("denver"), 39.8561, -104.6737),
        Entry("PHL", listOf("philadelphia"), 39.8729, -75.2437),
        Entry("CHS", listOf("charleston"), 32.8986, -80.0405),
        Entry("GSP", listOf("greenville", "spartanburg"), 34.8957, -82.2189),
        Entry("BNA", listOf("nashville"), 36.1245, -86.6782),
        Entry("BWI", listOf("baltimore", "thurgood marshall", "bwi"), 39.1754, -76.6684),
        Entry("MSP", listOf("minneapolis", "saint paul", "st paul", "st. paul"), 44.8848, -93.2223),
        Entry("MHT", listOf("manchester"), 42.9326, -71.4357),
        Entry("CMH", listOf("columbus", "john glenn"), 39.9980, -82.8919),
        Entry("BER", listOf("berlin", "brandenburg"), 52.3667, 13.5033),
        Entry("DUS", listOf("dusseldorf", "duesseldorf"), 51.2895, 6.7668),
        Entry("MUC", listOf("munich", "munchen", "muenchen", "franz josef strauss"), 48.3537, 11.7750),
        Entry("CGN", listOf("cologne", "koln", "koeln", "bonn"), 50.8659, 7.1427),
        Entry("ARN", listOf("arlanda", "stockholm"), 59.6519, 17.9186),
        Entry("GOT", listOf("landvetter", "gothenburg", "goteborg"), 57.6628, 12.2798),
        Entry("OSL", listOf("oslo", "gardermoen"), 60.1976, 11.1004),
        Entry("BGO", listOf("bergen", "flesland"), 60.2934, 5.2181),
        Entry("SVG", listOf("stavanger", "sola"), 58.8767, 5.6378),
        Entry("CPH", listOf("copenhagen", "kobenhavn", "k\u00F8benhavn", "kastrup"), 55.6180, 12.6508),
        Entry("HEL", listOf("helsinki", "vantaa"), 60.3172, 24.9633),
        Entry("BUD", listOf("budapest", "liszt ferenc"), 47.4369, 19.2556),
        Entry("LUX", listOf("luxembourg", "findel", "luxemburg"), 49.6233, 6.2044),
        Entry("FCO", listOf("fiumicino", "leonardo da vinci", "rome", "roma"), 41.8003, 12.2389),
        Entry("HYD", listOf("hyderabad", "rajiv gandhi", "shamshabad"), 17.2403, 78.4294),
        Entry("BLR", listOf("bengaluru", "bangalore", "kempegowda"), 13.1986, 77.7066),
        Entry("TAE", listOf("daegu"), 35.8941, 128.6589),
        Entry("CJJ", listOf("cheongju"), 36.7166, 127.4991),
        Entry("HND", listOf("haneda", "tokyo international"), 35.5494, 139.7798),
        Entry("SYD", listOf("sydney", "kingsford smith"), -33.9399, 151.1753),
        Entry("BOG", listOf("bogota", "el dorado"), 4.7016, -74.1469),
    )

    internal val ENTRIES: List<Entry> = OFFICIAL_ENTRIES + SECONDARY_AIRPORT_ENTRIES

    /** How far a place may sit from the airport's reference point (big airports spread over several km). */
    const val MAX_KM = 10.0

    private val AIRPORT_WORD = Regex(
        """\b(airport|aeroport|aeropuerto|aeroporto|aerodrom|aerodromo|flughafen|flughafe|lufthavn|flygplats|lentoasema|repuloter|flyplass|luchthaven|lotnisko|letiste|letisko|letalisce|havalimani|zracna luka|bandara|bandar udara|lapangan terbang|flugvollur|lennujaam|lidosta|oro uostas|aeroporti)\b""",
    )
    private val CATEGORY_AIRPORT = Regex("""\b(airport|aerodrome)$""")
    private val NOT_THE_AIRPORT = Regex(
        """\b(parking|hotel|inn|motel|rental|rent a car|shuttle|terminal|cargo|lounge|station|heliport|helipad|seaplane|water|harbou?r|float|restaurant|cafe|shop|store|gate|hangar|flight school|flying club|museum|taxi)\b""",
    )

    /**
     * The IATA code of the airport that [name] / [category] at ([lat], [lng]) is, or null. [category] may be null
     * for a bare map label; then the name has to end in an airport word.
     */
    fun iataFor(name: String?, category: String?, lat: Double, lng: Double): String? {
        val n = fold(name.orEmpty())
        if (n.isBlank() || !lat.isFinite() || !lng.isFinite()) return null
        if (NOT_THE_AIRPORT.containsMatchIn(n)) return null
        val cat = fold(category.orEmpty())
        val isAirport = if (cat.isNotBlank()) {
            CATEGORY_AIRPORT.containsMatchIn(cat) || AIRPORT_WORD.containsMatchIn(cat) || cat.endsWith("airport")
        } else n.trimEnd().let { AIRPORT_WORD.containsMatchIn(it) }
        if (!isAirport) return null
        val codeWords = Regex("""[^a-z0-9]""").split(n).toSet()
        return ENTRIES
            .filter { e -> e.keywords.any { it in n } || e.iata.lowercase() in codeWords }
            .map { it to distanceKm(lat, lng, it.lat, it.lng) }
            .filter { it.second <= MAX_KM }
            .minByOrNull { it.second }
            ?.first?.iata
    }

    /** The IATA code of the registry airport an OpenMapTiles `aerodrome_label` carries, when it is one of ours; else null. */
    fun registered(iata: String?): String? = iata?.trim()?.uppercase()?.takeIf { code -> ENTRIES.any { it.iata == code } }

    /** A readable source name for the footer ("CATSA"), from the adapter's host-like [source] id. */
    fun sourceLabel(source: String): String = when {
        source.contains("catsa") -> "CATSA"
        source.contains("dublinairport") -> "Dublin Airport"
        source.contains("frankfurt") -> "Fraport"
        source.contains("slcairport") -> "Salt Lake City Airport"
        source.contains("metroairport") -> "Detroit Metro Airport"
        source.contains("pdx.com") -> "Port of Portland"
        source.contains("clevelandairport") -> "Cleveland Hopkins"
        source.contains("cltairport") -> "Charlotte Douglas"
        source.contains("goaa.aero") -> "Orlando International"
        source.contains("houstonairports") -> "Houston Airports"
        source.contains("flyreagan") -> "Reagan National"
        source.contains("flydulles") -> "Dulles International"
        source.contains("flydenver") -> "Denver International"
        source.contains("phl.org") -> "Philadelphia International"
        source.contains("gspairport") -> "GSP Airport"
        source.contains("flynashville") -> "Nashville International"
        source.contains("bwiairport") -> "BWI Marshall"
        source.contains("mspairport") -> "MSP Airport"
        source.contains("flymanchester") -> "Manchester-Boston"
        source.contains("flycolumbus") -> "John Glenn Columbus"
        source.contains("berlin-airport") -> "Berlin Brandenburg"
        source.contains("dus.com") -> "Dusseldorf Airport"
        source.contains("passngr.de") -> "Munich Airport"
        source.contains("koeln-bonn-airport") -> "Cologne Bonn Airport"
        source.contains("swedavia") -> "Swedavia"
        source.contains("avinor") -> "Avinor"
        source.contains("cph.dk") -> "Copenhagen Airport"
        source.contains("finavia") -> "Finavia"
        source.contains("bud.hu") -> "Budapest Airport"
        source.contains("lux-airport") -> "lux-Airport"
        source.contains("adr.it") -> "Aeroporti di Roma"
        source.contains("hyderabad.aero") -> "Hyderabad Airport"
        source.contains("bengaluruairport") -> "Bengaluru Airport"
        source.contains("sydneyairport") -> "Sydney Airport"
        source.contains("eldorado.aero") -> "El Dorado Airport"
        source.contains("vacan.com") -> "ANA Haneda"
        source.contains("lufthaven") -> "Lufthaven"
        source.contains("flightqueue") -> "FlightQueue"
        else -> source
    }

    /** The public page of the source for [iata] (the CATSA airport page; else the operator's site), or null for an unknown id. */
    fun sourcePage(iata: String, source: String): String? {
        val code = iata.trim().uppercase()
        return when {
            source.contains("catsa") -> CATSA_SLUGS[code]?.let { "https://www.catsa-acsta.gc.ca/en/airport/$it" }
            source.contains("dublinairport") -> "https://www.dublinairport.com"
            source.contains("frankfurt") -> "https://www.frankfurt-airport.com"
            source.contains("slcairport") -> "https://slcairport.com"
            source.contains("metroairport") -> "https://www.metroairport.com"
            source.contains("pdx.com") -> "https://www.pdx.com"
            source.contains("clevelandairport") -> "https://www.clevelandairport.com"
            source.contains("cltairport") -> "https://www.cltairport.com/airport-info/security/"
            source.contains("goaa.aero") -> "https://flymco.com/"
            source.contains("houstonairports") -> "https://www.fly2houston.com/"
            source.contains("flyreagan") -> "https://www.flyreagan.com/"
            source.contains("flydulles") -> "https://www.flydulles.com/"
            source.contains("flydenver") -> "https://www.flydenver.com/security/"
            source.contains("phl.org") -> "https://www.phl.org/flights/security-information/checkpoint-hours"
            source.contains("gspairport") -> "https://gspairport.com/"
            source.contains("flynashville") -> "https://flynashville.com/"
            source.contains("bwiairport") -> "https://bwiairport.com/"
            source.contains("mspairport") -> "https://www.mspairport.com/airport/security-screening/security-wait-times"
            source.contains("flymanchester") -> "https://www.flymanchester.com/"
            source.contains("flycolumbus") -> "https://flycolumbus.com/passengers/security/"
            source.contains("berlin-airport") -> "https://ber.berlin-airport.de/en.html"
            source.contains("dus.com") -> "https://www.dus.com/en"
            source.contains("passngr.de") -> "https://www.munich-airport.com/"
            source.contains("koeln-bonn-airport") -> "https://www.koeln-bonn-airport.de/en/"
            source.contains("swedavia") -> "https://www.swedavia.com/"
            source.contains("avinor") -> "https://avinor.no/en/"
            source.contains("cph.dk") -> "https://www.cph.dk/en"
            source.contains("finavia") -> "https://www.finavia.fi/en/airports/helsinki-airport/airport/predicted-queue-time"
            source.contains("bud.hu") -> "https://www.bud.hu/en/flight-and-travel-information/travel/security-screening"
            source.contains("lux-airport") -> "https://www.lux-airport.lu/check-in-and-travel/security/"
            source.contains("adr.it") -> "https://www.adr.it/web/aeroporti-di-roma-en"
            source.contains("hyderabad.aero") -> "https://www.hyderabad.aero/wait-time"
            source.contains("bengaluruairport") -> "https://www.bengaluruairport.com/travellers/at-the-airport/estimatedWaitTime"
            source.contains("sydneyairport") -> "https://www.sydneyairport.com.au/securityscreening"
            source.contains("eldorado.aero") -> "https://eldorado.aero/en/informacion-en-tiempo-real/tiempo-en-filas"
            source.contains("vacan.com") -> "https://www.ana.co.jp/ja/jp/guide/congestion/"
            source.contains("lufthaven") -> "https://github.com/Lufthaven/lufthaven-mcp"
            source.contains("flightqueue") -> "https://flightqueue.com/airport/$code"
            else -> null
        }
    }

    internal fun fold(s: String): String =
        Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase().replace('’', '\'').trim()

    internal fun distanceKm(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * r * asin(sqrt(a))
    }
}
