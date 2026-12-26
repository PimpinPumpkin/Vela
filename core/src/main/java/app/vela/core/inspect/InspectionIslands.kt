package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/*
 * The Channel Islands. Neither bailiwick is in the Food Standards Agency's API, and each publishes its whole directory as one document:
 *  - Jersey "Eat Safe" (Government of Jersey): one plain JSON array, no key, about 280 KB, 1,017 rows.
 *  - Guernsey, Alderney, Sark and Herm "Food Hygiene Information Scheme" (Government of Guernsey): one HTML page whose hidden div holds the directory as JSON, about 634 KB.
 * Neither carries coordinates, so a place is matched by business name plus postcode, or by business name plus house number and street when either side has no postcode; a name alone
 * never matches and a different business at the same address gets nothing. The document is read through the capped fetcher only when a place inside the island group is opened,
 * and the parsed list is kept [IslandListSource.TTL_MS] (7 days, the freshness of a cached hit).
 */

/** A premises of an island list, reduced to what matching and the row need. [address] is the street part without the postcode; [post] is "JE2 3NJ" shaped, or null. */
internal class IslandRow(val name: String, val address: String?, val post: String?, val rating: Int, val date: String)

/** A transport that can read one reply beyond the usual 600 KB cap (the capped fetcher's own larger cap, longer timeouts, the same per-host backoff). */
interface InspectionLargeGet {
    suspend fun getLarge(url: String, maxBytes: Long): String?
}

internal abstract class IslandListSource(
    private val http: InspectionHttp,
    private val clock: () -> Long,
) : FoodInspectionSource {
    protected abstract val url: String
    protected abstract val authority: String
    protected abstract val page: String
    private val boxes: List<List<Double>> get() = BOXES.getValue(id)

    internal abstract fun parse(body: String): List<IslandRow>

    /** The shape of a rating in this scheme's scale; null for a number the scheme does not use. */
    internal abstract fun status(rating: Int): InspectionStatus?

    override fun covers(lat: Double, lng: Double, country: String?) = boxes.any { bbox(lat, lng, it[0], it[1], it[2], it[3]) }

    @Volatile private var cached: Pair<Long, List<IslandRow>>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val addr = address ?: return null
        val post = postcode(addr)
        val here = stripPostcode(addr)
        val key = InspectionMatcher.addressKey(here)
        // a name alone never matches: the place needs a postcode or a house number and street before the list is read
        if (post == null && key == null) return null
        val rows = list() ?: return null

        // 1. the same business in the same postcode (two different house numbers in one postcode are two premises)
        if (post != null) {
            val number = key?.first?.toIntOrNull()
            val same = rows.filter { r ->
                r.post == post && InspectionMatcher.sameBusiness(name, r.name) &&
                    (key == null || r.address == null || InspectionMatcher.addressKey(inRange(r.address, number)).let { it == null || it == key })
            }
            val best = same.maxByOrNull { InspectionMatcher.nameSimilarity(name, it.name) }
            if (best != null) {
                InspectionMatcher.lastCandidates = rows.size
                InspectionMatcher.noteMatch(name, best.name, best.address, "postcode")
                return toRecord(best)
            }
        }
        // 2. the matcher's own rule: the same business at the same house number and first street word (a row with another postcode is another place)
        val number = key?.first?.toIntOrNull()
        val numbered = rows.filter { it.address != null && (post == null || it.post == null || it.post == post) }
        val cands = numbered.mapIndexed { i, r -> Premises(r.name, inRange(r.address!!, number), Double.NaN, Double.NaN, i.toString()) }
        val p = InspectionMatcher.match(name, here, LatLng(lat, lng), cands) ?: return null
        return toRecord(numbered[p.key.toInt()])
    }

    override suspend fun preload() { list() }

    private suspend fun list(): List<IslandRow>? {
        val now = clock()
        cached?.let { (at, rows) -> if (now - at in 0 until TTL_MS) return rows }
        val body = (if (http is InspectionLargeGet) http.getLarge(url, CAP) else http.get(url)) ?: return null
        val rows = parse(body)
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        cached = now to rows
        return rows
    }

    /** The row of the English UK pattern: "Food hygiene rating 5", the bare number as grade and status text, one entry (the schemes publish only the latest rating). */
    internal fun toRecord(r: IslandRow): InspectionRecord? {
        val status = status(r.rating) ?: return null
        val text = "Food hygiene rating ${r.rating}"
        return InspectionRecord(authority, status, r.rating.toString(), text, r.rating.toString(), r.date, listOf(InspectionEntry(r.date, text, status, null)), page)
    }

    /** "Bath Street 48-60" read at number 50 is "Bath Street 50": a range is the premises of every number inside it. */
    private fun inRange(street: String, number: Int?): String {
        val m = RANGE.find(street) ?: return street
        val lo = m.groupValues[1].toIntOrNull() ?: return street
        val hi = m.groupValues[2].toIntOrNull() ?: return street
        return if (number != null && number in lo..hi && hi - lo <= 40) street.replaceRange(m.range, number.toString()) else street
    }

    /** Rows with a name and a rating the scheme uses, how many a place could ever be matched to (a postcode, or a street with a house number). */
    internal fun matchable(rows: List<IslandRow>) = rows.count { it.post != null || (it.address != null && InspectionMatcher.addressKey(it.address) != null) }

    companion object {
        const val TTL_MS = 7L * 24 * 3600 * 1000
        const val CAP = 1_000_000L
        private val RANGE = Regex("(\\d+)\\s*[-–]\\s*(\\d+)")
        private val POST = Regex("(?i)\\b(?:JE|GY)\\d{1,2}\\s?\\d[A-Z]{2}\\b")

        /** Boxes [south, west, north, east], by source id; each stays clear of the French coast (the Cotentin is east of -1.9 at these latitudes) and of England. */
        val BOXES = mapOf(
            "je-eatsafe" to listOf(listOf(49.15, -2.27, 49.27, -2.00)),
            // Guernsey with Herm and Sark, then Alderney
            "gg-fhis" to listOf(listOf(49.40, -2.70, 49.52, -2.31), listOf(49.68, -2.30, 49.76, -2.10)),
        )

        /** "JE2 3NJ" from any spacing or case, null when the text holds no Channel Islands postcode. */
        fun postcode(text: String?): String? = text?.let { POST.find(it) }?.value?.uppercase()?.replace(" ", "")?.let { it.dropLast(3) + " " + it.takeLast(3) }

        fun stripPostcode(text: String): String = text.replace(POST, " ").replace(Regex("\\s{2,}"), " ").replace(Regex("(\\s*,)+\\s*$"), "").trim()

        fun clean(s: String?): String? = s?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }
    }
}

@Serializable
internal class JeRow(
    val Addr1: String? = null, val Addr3: String? = null, val Addr4: String? = null, val Addr6: String? = null,
    val Completiondate: String? = null, val Fulladdr: String? = null, val Postcd: String? = null, val Rating: String? = null,
)

/** Jersey Eat Safe: 5 excellent, 4 very good, 3 good (green), 2 poor (amber), 0 failure to comply with the law (red); there is no 1-star tier. */
internal class JerseyEatSafeSource(http: InspectionHttp, clock: () -> Long = System::currentTimeMillis) : IslandListSource(http, clock) {
    override val id = "je-eatsafe"
    override val url = URL
    override val authority = "Government of Jersey, Eat Safe"
    override val page = URL

    override fun status(rating: Int) = when (rating) {
        5, 4, 3 -> InspectionStatus.PASS
        2 -> InspectionStatus.CONDITIONAL
        0 -> InspectionStatus.FAIL
        else -> null
    }

    override fun parse(body: String): List<IslandRow> {
        val rows = try {
            JSON.decodeFromString<List<JeRow>>(body)
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad json")
        }
        return rows.mapNotNull { r ->
            val name = clean(r.Addr1) ?: return@mapNotNull null
            val rating = r.Rating?.trim()?.toIntOrNull()?.takeIf { status(it) != null } ?: return@mapNotNull null
            // the list's date is day/month/year; a row with no readable date shows nothing, as in the UK feed
            val date = try { LocalDate.parse(r.Completiondate?.trim().orEmpty(), DAY).toString() } catch (e: java.time.format.DateTimeParseException) { return@mapNotNull null }
            val street = clean(r.Addr3)
            val address = street?.let { listOfNotNull(it, clean(r.Addr4)?.takeIf { p -> postcode(p) == null }).joinToString(", ") }
            IslandRow(name, address, postcode(r.Postcd) ?: postcode(r.Fulladdr) ?: postcode(r.Addr6), rating, date)
        }
    }

    companion object {
        const val URL = "https://sojopendata.azurewebsites.net/eatsafe/json"
        private val DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy")
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

@Serializable
internal class GgRow(
    val TraderName: String? = null, val FHRSRating: Double? = null, val DtRated: String? = null,
    val ADDR2: String? = null, val ADDR3: String? = null, val ADDR4: String? = null, val ADDR5: String? = null,
    val ADDR6: String? = null, val ADDR7: String? = null, val ADDR8: String? = null, val FULLADDR: String? = null, val POSTCD: String? = null,
)

@Serializable
internal class GgDirectory(val results: List<GgRow> = emptyList())

/** Guernsey, Alderney, Sark and Herm: the FHRS scale of the UK (0 to 5, 10 = awaiting a rating, never shown), mapped exactly as the UK row maps it. */
internal class GuernseyFhisSource(http: InspectionHttp, clock: () -> Long = System::currentTimeMillis) : IslandListSource(http, clock) {
    override val id = "gg-fhis"
    override val url = URL
    override val authority = "Government of Guernsey, Food Hygiene Information Scheme"
    override val page = URL

    override fun status(rating: Int) = when (rating) {
        in 4..5 -> InspectionStatus.PASS
        in 2..3 -> InspectionStatus.CONDITIONAL
        in 0..1 -> InspectionStatus.FAIL
        else -> null
    }

    override fun parse(body: String): List<IslandRow> {
        val at = body.indexOf("ratingsData").takeIf { it >= 0 }?.let { body.indexOf("{\"results\"", it) } ?: -1
        if (at < 0) throw InspectionFetchException("no directory")
        val end = body.indexOf("</div>", at).takeIf { it > at } ?: body.length
        val dir = try {
            JSON.decodeFromString<GgDirectory>(body.substring(at, end))
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad json")
        }
        return dir.results.mapNotNull { r ->
            // home businesses have their name withheld; a rating of 10 is "awaiting rating"
            val name = clean(r.TraderName) ?: return@mapNotNull null
            val rating = r.FHRSRating?.toInt()?.takeIf { status(it) != null } ?: return@mapNotNull null
            val date = day(r.DtRated) ?: return@mapNotNull null
            val post = postcode(r.POSTCD) ?: postcode(r.FULLADDR)
            val lines = listOf(r.ADDR2, r.ADDR3, r.ADDR4, r.ADDR5, r.ADDR6, r.ADDR7, r.ADDR8).mapNotNull { clean(it) }
                .filter { postcode(it) == null && !it.equals(name, ignoreCase = true) }
            IslandRow(name, lines.joinToString(", ").takeIf { it.isNotEmpty() }, post, rating, date)
        }
    }

    companion object {
        const val URL = "https://www.gov.gg/fhis"
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }
    }
}

/** The sources of this file for the catalog. */
internal fun channelIslandSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(JerseyEatSafeSource(http), GuernseyFhisSource(http))
