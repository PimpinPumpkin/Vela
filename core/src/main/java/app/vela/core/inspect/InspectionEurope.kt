package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.InputStream
import java.time.LocalDate
import java.util.zip.GZIPInputStream

/*
 * Europe. Two sources that no generic reader covers:
 *  - Stockholm: the City's own food inspection e-service (a JSON POST search by street and number), a RESULT source.
 *  - A bundled list of published enforcement orders ([OrdersListSource]): Ireland's closure, prohibition and improvement orders, Germany's section 40
 *    publications and other lists that name a premises, an address and a date but offer no per-premises query. Kind CLOSED_BY_ORDER or PENALTY.
 */

/** The map writes some addresses and names with no-break spaces (U+00A0, U+202F, U+2007); the readers below split on plain spaces. */
internal fun plainSpaces(s: String?): String? = s?.replace(Regex("[\u00a0\u2007\u202f]"), " ")

/**
 * City of Stockholm Environment Administration, Livsmedelsinspektioner: one POST per place, by the street and house number of its address (the e-service
 * matches the start of a street address, so "Hjulsta Torg 2" lists every premises there). Each premises carries its inspections newest first with the
 * authority's own colors (green: no deviations, yellow: deviations; a red color, never seen among 230 premises, reads as serious deviations); a premises not inspected yet has no judgment and shows nothing.
 * The name AND the street address must agree through [InspectionMatcher]. Swedish status words are shown in English.
 */
internal class StockholmFoodSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "se-stockholm"

    /** The city of Stockholm and its surroundings; premises of other municipalities are not in the register, so they never match. */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 59.22, 17.75, 59.46, 18.25)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = lookupPlain(plainSpaces(name)!!, plainSpaces(address), lat, lng)

    private suspend fun lookupPlain(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val head = address?.substringBefore(',')?.trim()?.takeIf { it.any { c -> c.isLetter() } && it.any { c -> c.isDigit() } } ?: return null
        val form = http as? InspectionForm ?: return null
        val body = buildJsonObject {
            put("FoodPlaceName", ""); put("FoodPlaceAddress", head); put("FoodPlaceOrgNr", "")
            put("NoDeficiency", false); put("MinorDeficiency", false); put("Revisit", false)
            put("FacilityTypeGroups", JsonArray(emptyList()))
        }.toString()
        val reply = form.postLarge(URL, body, "application/json", 1_500_000L) ?: return null
        val rows = places(reply)
        val cands = rows.map { Premises(it.name, streetFirst(it.address), Double.NaN, Double.NaN, it.id) }
        val p = InspectionMatcher.match(name, streetFirst(address), LatLng(lat, lng), cands) ?: return null
        return toRecord(rows.first { it.id == p.key })
    }

    internal class Place(val id: String, val name: String, val address: String, val entries: List<InspectionEntry>)

    internal fun places(body: String): List<Place> {
        val arr = try {
            Json.parseToJsonElement(body) as? JsonArray
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        } ?: throw InspectionFetchException("bad json")
        return arr.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val id = o.str("Id") ?: return@mapNotNull null
            val list = (o["InspectionList"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
            val entries = list.mapNotNull { i ->
                val d = day(i.str("InspectionDate")) ?: return@mapNotNull null
                val color = Regex("label-(\\w+)").find(i.str("SummaryColour") ?: "")?.groupValues?.get(1)
                val areas = (i["ControlAreaList"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.str("Title") }?.mapNotNull { AREAS[it] }.orEmpty()
                val detail = if (areas.isEmpty()) "" else ": " + areas.joinToString(", ")
                when (color) {
                    "success" -> InspectionEntry(d, "No issues found", InspectionStatus.PASS, null)
                    "warning" -> InspectionEntry(d, "Issues found$detail", InspectionStatus.CONDITIONAL, null)
                    "danger" -> InspectionEntry(d, "Serious issues found$detail", InspectionStatus.FAIL, null)
                    else -> null
                }
            }
            Place(id, o.str("Name") ?: return@mapNotNull null, o.str("Address") ?: return@mapNotNull null, entries)
        }
    }

    internal fun toRecord(p: Place): InspectionRecord? {
        val e = p.entries.sortedByDescending { it.date }
        val last = e.firstOrNull() ?: return null
        return InspectionRecord(
            "City of Stockholm Environment Administration", last.status, last.result, last.result, null, last.date, e,
            "https://etjanster.stockholm.se/Livsmedelsinspektioner/",
        )
    }

    companion object {
        const val URL = "https://etjanster.stockholm.se/Livsmedelsinspektioner/Livsmedelsinspektioner/SearchFacilitiesMap"

        /** The authority's control areas, in English. */
        private val AREAS = mapOf(
            "Hygien" to "hygiene", "Information om livsmedel" to "food information", "Riskhantering" to "risk management", "Administration" to "administration",
            "Spårbarhet" to "traceability", "Specialinformation" to "special information",
        )
    }
}

/**
 * Linkoping Municipality (Linkopings kommun), Sweden: keyless open-data REST API for food control inspections
 * (livsmedelsdata.linkoping.se). One GET fetches the full facility list with each premises' latest inspection verdict,
 * date, street address and SWEREF 99 15 00 coordinates (about 516 KB, kept 7 days in memory); on a match, one optional
 * detail GET fetches the premises' earlier inspections. Premises without an inspection verdict show nothing.
 */
internal class LinkopingFoodSource(
    private val http: InspectionHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = "se-linkoping"

    /** Linkoping Municipality (excludes Norrkoping to the east and Motala to the west). */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 58.12, 15.20, 58.65, 16.05)

    internal class Item(
        val id: String,
        val name: String,
        val address: String?,
        val lat: Double,
        val lng: Double,
        val verdict: String,
        val date: String,
    )

    @Volatile private var cached: Pair<Long, List<Item>>? = null
    private val details = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<InspectionEntry>>>()

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? =
        lookupPlain(plainSpaces(name)!!, plainSpaces(address), lat, lng)

    private suspend fun lookupPlain(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val rows = list() ?: return null
        val cands = rows.map { Premises(it.name, streetFirst(it.address), it.lat, it.lng, it.id) }
        val p = InspectionMatcher.match(name, streetFirst(address), LatLng(lat, lng), cands) ?: return null
        val item = rows.first { it.id == p.key }
        val hist = detailHistory(item.id)
        return toRecord(item, hist)
    }

    override suspend fun preload() { list() }

    private suspend fun list(): List<Item>? {
        val now = clock()
        cached?.let { (at, rows) -> if (now - at in 0 until TTL_MS) return rows }
        val body = (if (http is InspectionLargeGet) http.getLarge(LIST_URL, CAP) else http.get(LIST_URL)) ?: return null
        val rows = parseList(body)
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        cached = now to rows
        return rows
    }

    private suspend fun detailHistory(id: String): List<InspectionEntry> {
        val now = clock()
        details[id]?.let { (at, entries) -> if (now - at in 0 until TTL_MS) return entries }
        val body = try {
            http.get(DETAIL_URL + enc(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return emptyList()
        val entries = try { parseDetail(body) } catch (e: Exception) { emptyList() }
        if (entries.isNotEmpty()) details[id] = now to entries
        return entries
    }

    internal fun parseList(body: String): List<Item> {
        val root = try {
            Json.parseToJsonElement(body) as? JsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        } ?: throw InspectionFetchException("bad json")
        val items = (root["items"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        return items.mapNotNull { o ->
            val id = o.str("anlaggningsId") ?: return@mapNotNull null
            val name = o.str("objektsnamn") ?: return@mapNotNull null
            val verdict = o.str("helhetsbedomning av tillsynen") ?: return@mapNotNull null
            if (verdictOf(verdict) == null) return@mapNotNull null
            val date = day(o.str("tillsynsDatumTid")) ?: return@mapNotNull null
            val north = o.num("geoPositionNorr")
            val east = o.num("geoPositionOst")
            val (la, lo) = if (!north.isNaN() && !east.isNaN() && north > 6_000_000.0 && east > 50_000.0) {
                sweref991500ToWgs84(north, east)
            } else {
                Double.NaN to Double.NaN
            }
            Item(id, name, o.str("adress"), la, lo, verdict, date)
        }
    }

    internal fun parseDetail(body: String): List<InspectionEntry> {
        val root = Json.parseToJsonElement(body) as? JsonObject ?: return emptyList()
        val list = (root["tillsyner"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
        return list.mapNotNull { t ->
            val d = day(t.str("tillsynsDatumTid")) ?: return@mapNotNull null
            val raw = t.str("helhetsbedomning av tillsynen") ?: return@mapNotNull null
            val (status, label) = verdictOf(raw) ?: return@mapNotNull null
            InspectionEntry(d, label, status, null)
        }
    }

    internal fun toRecord(item: Item, history: List<InspectionEntry>): InspectionRecord? {
        val (status, label) = verdictOf(item.verdict) ?: return null
        val entries = (history + InspectionEntry(item.date, label, status, null))
            .distinctBy { it.date + "|" + it.result }
            .sortedByDescending { it.date }
        val last = entries.firstOrNull() ?: return null
        return InspectionRecord(
            AUTHORITY, last.status, last.result, last.result, null, last.date, entries, PAGE,
        )
    }

    companion object {
        const val LIST_URL = "https://livsmedelsdata.linkoping.se/api/v1/Anlaggningar/medsenastetillsyn"
        const val DETAIL_URL = "https://livsmedelsdata.linkoping.se/api/v1/Anlaggningar/"
        const val PAGE = "https://www.linkoping.se/bygga-och-bo/livsmedel"
        const val AUTHORITY = "Linkoping Municipality, Food Control"
        const val TTL_MS = 7L * 24 * 3600 * 1000
        const val CAP = 1_500_000L

        internal fun verdictOf(raw: String): Pair<InspectionStatus, String>? = when (foldWords(raw)) {
            "utan avvikelse" -> InspectionStatus.PASS to "No issues found"
            "atgardad" -> InspectionStatus.PASS to "Issues resolved"
            "godtagbar" -> InspectionStatus.PASS to "Acceptable"
            "avvikelse" -> InspectionStatus.CONDITIONAL to "Issues found"
            "kvarstar" -> InspectionStatus.FAIL to "Unresolved issues"
            "ej godtagbar" -> InspectionStatus.FAIL to "Not acceptable"
            else -> null
        }

        /** Convert SWEREF 99 15 00 (EPSG:3009, central meridian 15.0 E, false easting 150,000 m, GRS80) to WGS84 (lat, lng). */
        internal fun sweref991500ToWgs84(north: Double, east: Double): Pair<Double, Double> {
            val a = 6378137.0
            val f = 1.0 / 298.257222101
            val e2 = f * (2.0 - f)
            val n = f / (2.0 - f)
            val n2 = n * n
            val n3 = n2 * n
            val n4 = n2 * n2
            val aHat = a / (1.0 + n) * (1.0 + n2 / 4.0 + n4 / 64.0)
            val d1 = n / 2.0 - 2.0 * n2 / 3.0 + 37.0 * n3 / 96.0 - n4 / 360.0
            val d2 = n2 / 48.0 + n3 / 15.0 - 437.0 * n4 / 1440.0
            val d3 = 17.0 * n3 / 480.0 - 37.0 * n4 / 840.0
            val d4 = 4397.0 * n4 / 161280.0
            val e4 = e2 * e2
            val e6 = e4 * e2
            val e8 = e4 * e4
            val aStar = e2 + e4 + e6 + e8
            val bStar = -(7.0 * e4 + 17.0 * e6 + 30.0 * e8) / 6.0
            val cStar = (224.0 * e6 + 889.0 * e8) / 120.0
            val dStar = -(4279.0 * e8) / 1260.0
            val xi = north / aHat
            val eta = (east - 150000.0) / aHat
            val xiP = xi -
                d1 * kotlin.math.sin(2.0 * xi) * kotlin.math.cosh(2.0 * eta) -
                d2 * kotlin.math.sin(4.0 * xi) * kotlin.math.cosh(4.0 * eta) -
                d3 * kotlin.math.sin(6.0 * xi) * kotlin.math.cosh(6.0 * eta) -
                d4 * kotlin.math.sin(8.0 * xi) * kotlin.math.cosh(8.0 * eta)
            val etaP = eta -
                d1 * kotlin.math.cos(2.0 * xi) * kotlin.math.sinh(2.0 * eta) -
                d2 * kotlin.math.cos(4.0 * xi) * kotlin.math.sinh(4.0 * eta) -
                d3 * kotlin.math.cos(6.0 * xi) * kotlin.math.sinh(6.0 * eta) -
                d4 * kotlin.math.cos(8.0 * xi) * kotlin.math.sinh(8.0 * eta)
            val phiStar = kotlin.math.asin(kotlin.math.sin(xiP) / kotlin.math.cosh(etaP))
            val dLam = kotlin.math.atan(kotlin.math.sinh(etaP) / kotlin.math.cos(xiP))
            val lon = Math.toRadians(15.0) + dLam
            val s = kotlin.math.sin(phiStar)
            val s2 = s * s
            val lat = phiStar + s * kotlin.math.cos(phiStar) * (aStar + bStar * s2 + cStar * s2 * s2 + dStar * s2 * s2 * s2)
            return Math.toDegrees(lat) to Math.toDegrees(lon)
        }
    }
}

/**
 * Belgium, Federal Agency for the Safety of the Food Chain (FASFC), Food Hygiene Rating (fhr.favv-afsca.be): the agency's own search page, asked in English, is
 * rendered on the server and lists each operator with its street, postcode and the rating of its last inspection. A place with coordinates is asked by location
 * first (the 10 operators nearest, nearest first), which needs no query word; when that reply holds no match (or the request fails) the page is asked once more by
 * the longest word of the name and the postcode. Both replies are read the same way: the name AND the street and house number (a range such as 14-22 holds the
 * number between) must agree through [InspectionMatcher], so an operator at the address under another name is another business and the address alone never accepts.
 * Two requests at most, one when the location reply answers, and only the name request for a place without coordinates. An operator with no rating
 * ("No recent inspection") shows nothing. The log line's rule says which request answered (location or name).
 * The agency publishes no inspection date, so the record carries none.
 */
internal class FasfcSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "be-fasfc"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 49.49, 2.54, 51.51, 6.41) && !inCountry(lat, lng, "NL")

    /** [note] is the small line under the rating ("preliminary assessment, pending a re-inspection"), null when the card has none. */
    internal class Card(val id: String, val name: String, val street: String, val post: String, val rating: String?, val note: String? = null)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = lookupPlain(plainSpaces(name)!!, plainSpaces(address), lat, lng)

    private suspend fun lookupPlain(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val addr = address ?: return null
        val post = POST.findAll(addr).lastOrNull()?.value ?: return null
        val number = Regex("\\d+").find(streetFirst(addr) ?: return null)?.value?.toIntOrNull()
        val street = streetFirst(inRange(addr, number)) ?: return null // a place at "Grand-Place 24-25" is asked at 24
        fun cand(c: Card) = Premises(c.name, streetFirst(inRange(c.street, number)) + " " + c.post, Double.NaN, Double.NaN, c.id)
        if (!(lat.isNaN() || lng.isNaN() || (lat == 0.0 && lng == 0.0))) {
            // By location first: the 10 operators nearest the place, nearest first, matched exactly like the name request's reply (the name AND the street and house number
            // must agree through the matcher; an operator at the address under another name is another business). It needs no query word, and finds an operator the one
            // word of the name request does not. A reply with no match, or a failed request, is nothing: the name request below then runs as it always did.
            val located = try {
                http.get("$BASE?q=&location=on&latitude=" + "%.6f".format(java.util.Locale.ROOT, lat) + "&longitude=" + "%.6f".format(java.util.Locale.ROOT, lng))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            if (located != null) {
                val near = cards(located).filter { it.post == post && it.rating != null }.distinctBy { it.id }
                val p = InspectionMatcher.match(name, street, LatLng(lat, lng), near.map(::cand))
                if (p != null) {
                    InspectionMatcher.noteMatch(name, p.name, p.address, "location")
                    return toRecord(near.first { it.id == p.key })
                }
            }
        }
        val word = queryWord(name) ?: return null
        val html = http.get("$BASE?q=" + enc("$word $post") + "&location=off") ?: return null
        val cards = cards(html).filter { it.post == post && it.rating != null }
        val p = InspectionMatcher.match(name, street, LatLng(lat, lng), cards.map(::cand)) ?: return null
        InspectionMatcher.noteMatch(name, p.name, p.address, "name")
        return toRecord(cards.first { it.id == p.key })
    }

    /** The longest word of the name that is no stop word, as written (the agency's search folds accents itself). */
    internal fun queryWord(name: String): String? {
        val keep = partWords(name).toSet() // "McDonald" of "McDonald's", or such a name was never asked
        return name.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 3 && InspectionMatcher.fold(it) in keep }.maxByOrNull { it.length }
    }

    /** "Rue des Bouchers 14-22" read at number 18 is "Rue des Bouchers 18": a range of numbers is the premises of every number inside it. */
    internal fun inRange(street: String, number: Int?): String {
        val m = RANGE.find(street) ?: return street
        val lo = m.groupValues[1].toInt()
        val hi = m.groupValues[2].toInt()
        return if (number != null && number in lo..hi) street.replaceRange(m.range, number.toString()) else street
    }

    internal fun cards(html: String): List<Card> =
        CARD.findAll(html).mapNotNull { m ->
            val body = m.groupValues[2]
            val name = Regex("<strong>(.*?)</strong>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)?.let { htmlText(it) } ?: return@mapNotNull null
            val addr = Regex("<address[^>]*>(.*?)</address>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1) ?: return@mapNotNull null
            val lines = addr.split(Regex("<br\\s*/?>")).map { htmlText(it) }.filter { it.isNotEmpty() }
            val post = lines.lastOrNull()?.let { POST.find(it)?.value } ?: return@mapNotNull null
            val rating = Regex("fhr-rating-overview.*?<strong[^>]*>(.*?)</strong>", RegexOption.DOT_MATCHES_ALL).find(body)?.groupValues?.get(1)?.let { htmlText(it) }
            val note = body.substringAfter("fhr-rating-overview", "").let { NOTE.find(it)?.groupValues?.get(1)?.let { n -> htmlText(n) } }?.takeIf { it.isNotEmpty() }
            Card(m.groupValues[1], name, lines.first(), post, rating, note)
        }.toList()

    internal fun toRecord(c: Card): InspectionRecord? {
        val rating = c.rating?.trim() ?: return null
        val lower = rating.lowercase()
        // A rating the agency marks as a first look ("Satisfactory ... preliminary assessment, pending a re-inspection", also "evaluation provisoire" and "voorlopige evaluatie") is amber whatever its word.
        val pending = PENDING.any { it in (lower + " " + (c.note ?: "").lowercase()) }
        val base = when {
            lower in setOf("excellent", "very good", "good", "tres bien", "très bien", "bien", "uitstekend", "zeer goed", "goed") -> InspectionStatus.PASS
            lower.startsWith("satisfactory") || lower.startsWith("satisfaisant") || lower.startsWith("voldoende") -> InspectionStatus.CONDITIONAL
            lower in setOf("to be improved", "a améliorer", "à améliorer", "a ameliorer", "te verbeteren") -> InspectionStatus.FAIL
            else -> null
        }
        val status = (if (pending) InspectionStatus.CONDITIONAL else base) ?: return null
        val extra = c.note?.takeIf { it.isNotEmpty() && it.lowercase() !in lower }
        val text = "Food hygiene rating: " + rating + (extra?.let { " ($it)" } ?: "")
        return InspectionRecord(
            "Federal Agency for the Safety of the Food Chain (FASFC), Food Hygiene Rating", status, text, text, rating, "",
            listOf(InspectionEntry("", text, status, null)), "https://fhr.favv-afsca.be/en/operator/" + c.id,
        )
    }

    companion object {
        const val BASE = "https://fhr.favv-afsca.be/en"
        /** A Belgian postcode: four digits, not the start of a Dutch one ("6211 AB"). */
        private val POST = Regex("(?<!\\d)\\d{4}(?!\\d)(?!\\s?[A-Z]{2}\\b)")
        private val RANGE = Regex("(\\d+)\\s*[-–]\\s*(\\d+)")
        private val NOTE = Regex("<span[^>]*smaller[^>]*>(.*?)</span>", RegexOption.DOT_MATCHES_ALL)
        private val PENDING = listOf("preliminary", "provisoire", "voorlopig", "re-inspection", "recontrôle", "hercontrole")
        private val CARD = Regex("<a href=\"/en/operator/([0-9a-f-]+)[^\"]*\"[^>]*fhr-establishment-result\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL)
    }
}

/**
 * A bundled list of published enforcement orders: one tab-separated row per order (name, street and house number, town, date, kind code, text, id), gzip, built by
 * the job's script from the authority's own list. The authority publishes no per-premises query, so a premises on the list shows a row and every other premises
 * shows none (absence says nothing). An order stays on the sheet for [def].keepDays after its date; a closure with no end date shows as closed only for 90 days
 * and as a past order after that, because the bundle is a snapshot.
 */
internal class OrdersDef(
    val id: String,
    val authority: String,
    /** Bounding boxes [south, west, north, east] the list covers. */
    val boxes: List<List<Double>>,
    val resources: List<String>,
    /** Record kind: CLOSED_BY_ORDER or PENALTY. */
    val kind: String,
    /** The list's public page. */
    val page: String,
    /** How long, in days from its date, an order is shown. */
    val keepDays: Long,
    /** The map writes this country's addresses town first ("Budapest, Wesselenyi utca 18, 1077 Hungary"): the street is the first later part with a house number. */
    val townFirst: Boolean = false,
)

internal class OrdersListSource(
    private val def: OrdersDef,
    private val open: (String) -> InputStream? = { r -> OrdersListSource::class.java.getResourceAsStream(r) },
    private val today: () -> LocalDate = { LocalDate.now() },
) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = def.boxes.any { bbox(lat, lng, it[0], it[1], it[2], it[3]) }

    internal class Row(val name: String, val street: String, val town: String, val date: String, val code: String, val text: String, val key: String)

    private val rows: List<Row> by lazy {
        val out = ArrayList<Row>()
        for (res in def.resources) {
            try {
                open(res)?.use { raw ->
                    GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        val f = line.split('\t')
                        if (f.size >= 7) out.add(Row(f[0], f[1], f[2], f[3], f[4], f[5], f[6]))
                    }
                }
            } catch (e: java.io.IOException) {
                // a missing or damaged list answers nothing
            }
        }
        out
    }

    /** Orders whose address has a house number, by house number and street word. */
    private val byKey: Map<Pair<String, String>, List<Row>> by lazy {
        rows.groupBy { InspectionMatcher.addressKey(norm(streetFirst(it.street))) ?: ("" to it.name) }.filterKeys { it.first.isNotEmpty() }
    }

    /** Orders whose address has no house number ("Main Street Abbeyfeale"): they match by every word of that address standing in the place's address. */
    private val unnumbered: List<Row> by lazy { rows.filter { InspectionMatcher.addressKey(norm(streetFirst(it.street))) == null } }

    /** "Koenigstr.", "Koenigstrasse" and "Koenigstraße" are one street word, "Main St" and "Main Street" are matched by the matcher itself. */
    private fun norm(s: String?): String? = s?.replace(STR, "str")

    /**
     * The map writes a Hungarian address town first ("Budapest, Wesselenyi utca 18, 1077 Hungary") and some places postcode first ("1055 Budapest, Szent Istvan krt. 3."):
     * the street is the first part that has a letter and a number and does not start with a postcode.
     */
    internal fun townFirstStreet(address: String?): String? {
        val parts = address?.split(',')?.map { it.trim() } ?: return null
        return parts.firstOrNull { p -> p.any { it.isLetter() } && p.any { it.isDigit() } && !POSTAL_LEAD.containsMatchIn(p) } ?: address
    }

    /** The address itself, and for a range of at most 12 numbers ("7-9") one address per number in it. */
    private fun numbers(raw: String): List<String> {
        val m = RANGE.find(raw) ?: return listOf(raw)
        val lo = m.groupValues[1].toIntOrNull() ?: return listOf(raw)
        val hi = m.groupValues[2].toIntOrNull() ?: return listOf(raw)
        if (hi < lo || hi - lo > 12) return listOf(raw)
        return (lo..hi).map { raw.replaceRange(m.range, it.toString()) }
    }

    private fun words(s: String): List<String> =
        InspectionMatcher.fold(s).split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.map { WORD_FORMS[it] ?: it }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? = lookupPlain(plainSpaces(name)!!, plainSpaces(address), lat, lng)

    private suspend fun lookupPlain(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val raw = (if (def.townFirst) townFirstStreet(address) else address) ?: return null
        val cutoff = today().minusDays(def.keepDays).toString()
        // "Szent Istvan krt. 7-9" holds the numbers 7, 8 and 9: a listed premises at any of them is at this address.
        for (variant in numbers(raw)) {
            val street = norm(streetFirst(variant)) ?: continue
            val key = InspectionMatcher.addressKey(street) ?: continue
            val near = byKey[key].orEmpty().filter { it.date >= cutoff }
            val cands = near.map { Premises(it.name, norm(streetFirst(it.street)) + ", " + it.town, Double.NaN, Double.NaN, it.key) }
            InspectionMatcher.match(name, street, LatLng(lat, lng), cands)?.let { p -> return toRecord(near.filter { it.key == p.key }) }
        }
        // No house number in the list: the listed address (street and town words) must stand whole in the place's address, and the name must be near-identical.
        val here = words(address ?: return null).toSet()
        val hit = unnumbered.filter { r ->
            r.date >= cutoff && words(r.street).let { w -> w.size >= 2 && here.containsAll(w) } &&
                InspectionMatcher.sameBusiness(name, r.name) && InspectionMatcher.nameSimilarity(name, r.name) >= 0.8
        }
        val first = hit.firstOrNull() ?: return null
        InspectionMatcher.noteMatch(name, first.name, first.street, "address")
        return toRecord(hit.filter { it.key == first.key })
    }

    /** A row's text is "headline | detail" (the sheet's title is the headline, the history page reads both) or the headline alone. */
    internal fun toRecord(orders: List<Row>): InspectionRecord? {
        val sorted = orders.distinctBy { it.date + it.text }.sortedByDescending { it.date }
        val e = sorted.map { InspectionEntry(it.date, it.text.replace(" | ", ": "), entryStatus(it), null) }
        val last = e.firstOrNull() ?: return null
        val head = sorted.first().text.substringBefore(" | ")
        return InspectionRecord(def.authority, last.status, head, head, null, last.date, e, def.page, null, def.kind)
    }

    /** A closure is "closed" for 90 days after it was served when the list shows no end; every other order is neutral on a penalty list and failed on a closure list. */
    private fun entryStatus(r: Row): InspectionStatus? = when {
        def.kind == "PENALTY" -> null
        r.code == "C" && r.date >= today().minusDays(90).toString() -> InspectionStatus.CLOSED
        else -> InspectionStatus.FAIL
    }

    internal fun size() = rows.size

    internal fun listed(): List<Row> = rows

    companion object {
        private val STR = Regex("(?i)(?<=\\p{L})(?:stra(?:ß|ss)e|str)\\.?(?=[\\s,]|$)")
        private val RANGE = Regex("(\\d+)\\s*[-–]\\s*(\\d+)")
        private val POSTAL_LEAD = Regex("^\\d{4,5}\\b")
        private val WORD_FORMS = mapOf("street" to "st", "road" to "rd", "avenue" to "ave", "lane" to "ln", "square" to "sq", "terrace" to "ter", "place" to "pl", "quay" to "qy", "park" to "pk", "upper" to "upr", "lower" to "lwr")
    }
}

private const val EU = "/app/vela/core/inspect/"

internal object InspectionEuropeLists {
    val all = listOf(
        OrdersDef(
            "ie-fsai-orders", "Food Safety Authority of Ireland, enforcement orders",
            listOf(listOf(51.3, -10.7, 55.45, -5.9)), listOf(EU + "eu_ie.tsv.gz"), "CLOSED_BY_ORDER",
            "https://www.fsai.ie/Enforcement-and-Legislation/Enforcement", 365,
        ),
        OrdersDef(
            "de-lfgb40", "Official food control, publication under section 40 (1a) LFGB",
            listOf(listOf(47.2, 5.8, 55.1, 15.1)), listOf(EU + "eu_de.tsv.gz"), "PENALTY",
            "https://www.gesetze-im-internet.de/lfgb/__40.html", 183,
        ),
        OrdersDef(
            "hu-nebih-violations", "National Food Chain Safety Office (Nebih), list of violations",
            listOf(listOf(45.7, 16.1, 48.6, 22.9)), listOf(EU + "eu_hu.tsv.gz"), "PENALTY",
            "https://portal.nebih.gov.hu/jogsertesek", 365, townFirst = true,
        ),
    )
}

/** The sources of this file for the catalog. */
internal fun europeInspectionSources(http: InspectionHttp): List<FoodInspectionSource> =
    listOf(StockholmFoodSource(http), LinkopingFoodSource(http), FasfcSource(http)) + InspectionEuropeLists.all.map { OrdersListSource(it) }
