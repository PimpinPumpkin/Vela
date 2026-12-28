package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import app.vela.core.util.scan
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/*
 * Bermuda and Punjab. Two official lists with no per-premises query, read the way the island lists are (InspectionIslands.kt): one list document
 * through the capped fetcher, kept 7 days, matched with the existing matcher, nothing fetched until the place has what the match needs.
 *  - Bermuda "Scores on the Doors" (Department of Health): one HTML list of every premises (name, parish, grade, last inspected) and one page per premises with its
 *    street address and grade history. The list has no address, so a premises is CONFIRMED only by its page: the street and house number must agree with the place's.
 *  - Punjab Food Authority star rating: one open JSON POST lists the rated restaurants (all Lahore, about 110) with a position; a place matches on name AND position.
 *    The reply also carries owners' names and phone numbers: the model below has no field for them, so they are never read, kept, logged or shown.
 */

/** A premises of the Bermuda list; [grade] is one letter of [BermudaScoresSource.LABELS], [date] yyyy-MM-dd. */
internal class BmRow(val id: String, val name: String, val parish: String, val grade: String, val date: String)

/** A premises page: its street part (house number and street, no parish) and its inspections as (yyyy-MM-dd, grade). */
internal class BmDetail(val street: String, val history: List<Pair<String, String>>)

internal class BermudaScoresSource(
    private val http: InspectionHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = "bm-scores"

    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 32.24, -64.90, 32.40, -64.63)

    @Volatile private var cached: Pair<Long, List<BmRow>>? = null
    private val details = ConcurrentHashMap<String, Pair<Long, BmDetail>>()

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val addr = address ?: return null
        // a name alone never produces a row: the place needs a house number and street before anything is fetched
        if (InspectionMatcher.addressKey(addr) == null) return null
        val rows = list() ?: return null
        val parishes = parishesNamed(addr)
        val cands = rows.filter { InspectionMatcher.sameBusiness(name, it.name) && (parishes.isEmpty() || parishKey(it.parish) in parishes) }
            .sortedByDescending { InspectionMatcher.nameSimilarity(name, it.name) }
            .take(MAX_DETAILS)
        InspectionMatcher.lastCandidates = rows.size
        for (r in cands) {
            val d = detail(r.id) ?: continue
            if (!InspectionMatcher.sameAddress(addr, d.street)) continue
            InspectionMatcher.noteMatch(name, r.name, d.street, "address")
            return toRecord(r, d)
        }
        return null
    }

    override suspend fun preload() { list() }

    private suspend fun list(): List<BmRow>? {
        val now = clock()
        cached?.let { (at, rows) -> if (now - at in 0 until TTL_MS) return rows }
        val body = (if (http is InspectionLargeGet) http.getLarge(URL, IslandListSource.CAP) else http.get(URL)) ?: return null
        val rows = parseList(body)
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        cached = now to rows
        return rows
    }

    private suspend fun detail(id: String): BmDetail? {
        val now = clock()
        details[id]?.let { (at, d) -> if (now - at in 0 until TTL_MS) return d }
        val body = http.get(URL + "establishments/$id") ?: return null
        val d = parseDetail(body) ?: return null
        details[id] = now to d
        return d
    }

    internal fun parseList(body: String): List<BmRow> = ROW.scan(body).mapNotNull { hit ->
        val inner = hit.groupValues[2]
        val cells = CELL.findAll(inner).map { text(it.groupValues[1]) }.toList()
        val name = cells.getOrNull(0)?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val grade = BADGE.find(inner)?.groupValues?.get(1)?.takeIf { it in LABELS } ?: return@mapNotNull null
        val date = SORT.find(inner)?.groupValues?.get(1) ?: return@mapNotNull null
        BmRow(hit.groupValues[1], name, cells.getOrNull(1).orEmpty(), grade, date)
    }.toList()

    internal fun parseDetail(body: String): BmDetail? {
        val street = GEO.find(body)?.groupValues?.get(1)?.let { text(it).substringBefore(',').trim() }?.takeIf { it.isNotEmpty() } ?: return null
        val history = HISTORY.scan(body).mapNotNull { h ->
            val date = try { LocalDate.parse(h.groupValues[1], DAY).toString() } catch (e: DateTimeParseException) { return@mapNotNull null }
            val grade = h.groupValues[2].takeIf { it in LABELS } ?: return@mapNotNull null
            date to grade
        }.toList()
        return BmDetail(street, history)
    }

    /** The grade of the list is the current one; the page's visits fill the history (the list's own visit is added when the page lacks it). */
    internal fun toRecord(r: BmRow, d: BmDetail): InspectionRecord {
        val all = (d.history + (r.date to r.grade)).distinctBy { it.first }.sortedByDescending { it.first }
        val entries = all.map { (date, g) -> InspectionEntry(date, headline(g), status(g), null) }
        return InspectionRecord(AUTHORITY, status(r.grade), r.grade, headline(r.grade), r.grade, r.date, entries, URL + "establishments/" + r.id)
    }

    companion object {
        const val URL = "https://www.scoresonthedoors.bm/"
        const val AUTHORITY = "Government of Bermuda, Department of Health"
        const val TTL_MS = IslandListSource.TTL_MS
        const val MAX_DETAILS = 2

        /** The scheme's own scale (the site's About page): A Good, B Satisfactory, C Pass, D Poor, P Provisional, S Suspended, R Revoked. */
        val LABELS = mapOf("A" to "Good", "B" to "Satisfactory", "C" to "Pass", "D" to "Poor", "P" to "Provisional", "S" to "Suspended", "R" to "Revoked")

        /** A and B pass, C is the conditional level, D fails, S and R are closed; P (provisional, no inspection result yet) is neutral (null). */
        fun status(grade: String): InspectionStatus? = when (grade) {
            "A", "B" -> InspectionStatus.PASS
            "C" -> InspectionStatus.CONDITIONAL
            "D" -> InspectionStatus.FAIL
            "S", "R" -> InspectionStatus.CLOSED
            else -> null
        }

        fun headline(grade: String) = "Food hygiene grade: $grade (${LABELS[grade]})"

        private val ROW = Regex("""establishment-row"\s+data-href="[^"]*/establishments/(\d+)">(.*?)</tr>""", RegexOption.DOT_MATCHES_ALL)
        private val CELL = Regex("""<td[^>]*>(.*?)</td>""", RegexOption.DOT_MATCHES_ALL)
        private val BADGE = Regex("""rating-badge-([A-Z])"""")
        private val SORT = Regex("""data-sort="(\d{4}-\d{2}-\d{2})"""")
        private val GEO = Regex("""bi-geo-alt[^>]*></i>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL)
        private val HISTORY = Regex("""<td class="ps-4">\s*(\d{1,2} [A-Za-z]{3} \d{4})\s*</td>\s*<td[^>]*>\s*<span class="rating-badge rating-badge-([A-Z])"""")
        private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)
        private val PARISHES = setOf("devonshire", "hamilton", "cityofhamilton", "paget", "pembroke", "sandys", "smiths", "southampton", "stgeorges", "warwick")
        private val POSTCODE = Regex("(?i)\\b[A-Z]{2}\\s?\\d{2}\\b")

        private fun text(html: String) = unescapeHtml(html.replace(Regex("<[^>]+>"), " ")).replace(Regex("\\s+"), " ").trim()

        /** A parish as letters only, "Parish" and the second "Saint" spelling folded: "ST. GEORGE'S" and "Saint George's" are "stgeorges". */
        internal fun parishKey(s: String): String {
            var k = InspectionMatcher.fold(s).filter { it.isLetter() }.removeSuffix("parish")
            if (k.startsWith("saint")) k = "st" + k.removePrefix("saint")
            return if (k == "stgeorge") "stgeorges" else k
        }

        /**
         * The list's parishes the place's address names (a part after the street, without a postcode such as "HM 11"); empty when it names none.
         * "Hamilton" is both the city and a parish of the list, so it admits both.
         */
        internal fun parishesNamed(addr: String): Set<String> {
            val out = HashSet<String>()
            for (seg in addr.split(',').drop(1)) {
                val bare = seg.replace(POSTCODE, " ")
                if (bare.any { it.isDigit() }) continue
                val k = parishKey(bare)
                if (k !in PARISHES) continue
                out.add(k)
                if (k == "hamilton") out.add("cityofhamilton")
            }
            return out
        }
    }
}

@Serializable
internal class PkRow(
    val RestaurantName: String? = null, val Address: String? = null, val DistrictName: String? = null,
    val Latitude: String? = null, val Longitude: String? = null,
    val ObtainedScore: Double? = null, val TotalScore: Double? = null, val RatingDate: String? = null,
    val StarCount: Int? = null, val StarCountTitle: String? = null,
)

@Serializable
internal class PkData(val Restaurants: List<PkRow> = emptyList())

@Serializable
internal class PkResult(val Data: PkData? = null)

@Serializable
internal class PkReply(val Result: PkResult? = null)

/** A rated restaurant of the Punjab list, reduced to what matching and the row need (no owner, no phone: the list's reply holds them and nothing here reads them). */
internal class PkPlace(val name: String, val lat: Double, val lng: Double, val stars: Int, val title: String?, val score: Double?, val total: Double?, val date: String)

internal class PunjabStarSource(
    private val http: InspectionHttp,
    private val clock: () -> Long = System::currentTimeMillis,
) : FoodInspectionSource {
    override val id = "pk-pfa-star"

    /** The Punjab rectangle cut by the country outline, so Amritsar and Lahore's Indian side (inside the rectangle) ask nothing. */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 27.7, 69.3, 34.1, 75.4) && inCountry(lat, lng, "PK")

    @Volatile private var cached: Pair<Long, List<PkPlace>>? = null

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val here = LatLng(lat, lng)
        val rows = list() ?: return null
        val near = rows.filter { here.distanceTo(LatLng(it.lat, it.lng)) <= RADIUS_M }
        InspectionMatcher.lastCandidates = near.size
        if (near.isEmpty()) return null
        // the listed addresses are free text: the match is the name and the position, so the candidates carry no address
        val cands = near.mapIndexed { i, r -> Premises(r.name, null, r.lat, r.lng, i.toString()) }
        val p = InspectionMatcher.match(name, address, here, cands) ?: return null
        return toRecord(near[p.key.toInt()])
    }

    override suspend fun preload() { list() }

    private suspend fun list(): List<PkPlace>? {
        val now = clock()
        cached?.let { (at, rows) -> if (now - at in 0 until TTL_MS) return rows }
        val form = http as? InspectionForm ?: return null
        val body = form.post(URL, BODY, "application/json") ?: return null
        val rows = parse(body)
        if (rows.isEmpty()) throw InspectionFetchException("no rows")
        cached = now to rows
        return rows
    }

    internal fun parse(body: String): List<PkPlace> {
        val reply = try {
            JSON.decodeFromString<PkReply>(body)
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad json")
        }
        return reply.Result?.Data?.Restaurants.orEmpty().mapNotNull { r ->
            val name = r.RestaurantName?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val stars = r.StarCount?.takeIf { status(it) != null } ?: return@mapNotNull null
            val lat = r.Latitude?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: return@mapNotNull null
            val lng = r.Longitude?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: return@mapNotNull null
            val date = day(r.RatingDate) ?: return@mapNotNull null
            PkPlace(name, lat, lng, stars, r.StarCountTitle?.trim()?.takeIf { it.isNotEmpty() }, r.ObtainedScore, r.TotalScore, date)
        }
    }

    internal fun toRecord(p: PkPlace): InspectionRecord {
        val status = status(p.stars)
        val score = if (p.score != null && p.total != null) " (score ${num(p.score)} of ${num(p.total)})" else ""
        val text = "Punjab Food Authority rating: ${p.stars} star${if (p.stars == 1) "" else "s"}$score"
        return InspectionRecord(AUTHORITY, status, p.title ?: "${p.stars} stars", text, p.stars.toString(), p.date, listOf(InspectionEntry(p.date, text, status, null)), PAGE)
    }

    companion object {
        const val URL = "https://starrating.pfa.gop.pk/api/StarRating/Hotel/GetPopularHotelListWithStarCounts"
        const val PAGE = "https://starrating.pfa.gop.pk/"
        const val AUTHORITY = "Punjab Food Authority"
        const val TTL_MS = IslandListSource.TTL_MS
        const val RADIUS_M = 150.0

        /** The site's own request for "all ratings" (BuisnessName is the site's spelling); other DistrictId, StarCount, CurrentPage and RestaurantCount values list nothing more (measured 2026-12-03). */
        const val BODY = """{"BuisnessName":"","DistrictId":0,"StarCount":0,"RestaurantCount":0,"CurrentPage":0}"""
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** 5, 4 and 3 stars pass, 2 is the conditional level, 1 and 0 fail; the site shows 2 to 5. */
        fun status(stars: Int): InspectionStatus? = when (stars) {
            5, 4, 3 -> InspectionStatus.PASS
            2 -> InspectionStatus.CONDITIONAL
            1, 0 -> InspectionStatus.FAIL
            else -> null
        }

        private fun num(d: Double) = BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
    }
}

/** The sources of this file for the catalog. */
internal fun bermudaPunjabSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(BermudaScoresSource(http), PunjabStarSource(http))
