package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.util.Locale

/*
 * San Diego County, "SD Food Info" of the Department of Environmental Health and Quality (sp-usau-1203). One keyless form POST answers a place: the facilities
 * around a position with every inspection inline (type, score, grade, date and the violations found), so a lookup is exactly one request and no second step.
 * The reply also carries each facility's phone number: the model below has no field for it, so it is never read, kept, logged or shown. The facility
 * positions are the county's own geocode (several facilities of one block can share one point), so a place matches on the existing matcher's rule: the same business
 * AND either a position within the matcher's distance or the same street address.
 */
@Serializable
internal class SdViolation(@SerialName("major_violation") val major: String? = null, @SerialName("violation_text") val text: String? = null)

@Serializable
internal class SdInspection(
    val type: String? = null, val score: String? = null, val grade: String? = null,
    @SerialName("completed_date") val date: String? = null, val status: String? = null,
    val violations: List<SdViolation> = emptyList(),
)

@Serializable
internal class SdFacility(
    @SerialName("business_id") val id: String? = null, val name: String? = null, val address: String? = null,
    val lat: String? = null, @SerialName("long") val lng: String? = null,
    val inspections: List<SdInspection> = emptyList(),
)

@Serializable
internal class SdReply(val result: List<SdFacility> = emptyList())

internal class SanDiegoSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-ca-sandiego"

    /** San Diego County (Imperial, Orange and Riverside counties and Mexico lie partly inside the box; the country outline drops Tijuana, and an unlisted place is a miss). */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 32.53, -117.60, 33.51, -116.08) && inCountry(lat, lng, "US")

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        val body = "lat=${c6(lat)}&lng=${c6(lng)}&miles=$MILES&page_count=$PAGE_COUNT"
        val reply = form.postLarge(URL, body, "application/x-www-form-urlencoded; charset=UTF-8", CAP) ?: return null
        val list = parse(reply)
        val cands = list.map { it.first }
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), cands) ?: return null
        return list.first { it.first === p }.second
    }

    internal fun parse(body: String): List<Pair<Premises, InspectionRecord>> {
        val reply = try {
            JSON.decodeFromString<SdReply>(body)
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad json")
        }
        return reply.result.mapNotNull { f ->
            val name = f.name?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val rec = record(f) ?: return@mapNotNull null
            val lat = f.lat?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: Double.NaN
            val lng = f.lng?.trim()?.toDoubleOrNull()?.takeIf { it != 0.0 } ?: Double.NaN
            Premises(name, f.address?.trim(), lat, lng, f.id ?: name) to rec
        }
    }

    /** A visit that has a result: a letter grade, a score on a grading visit, or a closure order. Re-inspections, status checks and "No Access" visits carry a score of 0 and no result. */
    private fun entry(i: SdInspection, withText: Boolean): InspectionEntry? {
        val date = day(i.date) ?: return null
        val score = i.score?.trim()?.toIntOrNull()
        val grade = i.grade?.trim()?.uppercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
        val found = i.violations.mapNotNull { v -> v.text?.trim()?.takeIf { it.isNotEmpty() }?.let { (v.major.equals("Y", true)) to it } }
            .sortedByDescending { it.first }
        val tail = if (!withText || found.isEmpty()) "" else ": " + found.take(3).joinToString("; ") { (if (it.first) "Major: " else "") + it.second } +
            if (found.size > 3) "; and ${found.size - 3} more" else ""
        val status = i.status?.trim()
        return when {
            status.equals("Ordered Closed", true) -> InspectionEntry(date, "Ordered closed$tail", InspectionStatus.CLOSED, found.size)
            status.equals("Approved to Reopen", true) && grade == null -> InspectionEntry(date, "Approved to reopen", null, null)
            grade != null && score != null -> InspectionEntry(date, "Grade $grade, score $score$tail", level(grade), found.size)
            grade != null -> InspectionEntry(date, "Grade $grade$tail", level(grade), found.size)
            score != null && score > 0 -> InspectionEntry(date, "Inspection score $score of 100$tail", null, found.size)
            else -> null
        }
    }

    internal fun record(f: SdFacility): InspectionRecord? {
        // newest first; on one day a graded visit outranks an approval to reopen, which outranks the closure it lifts
        val visits = f.inspections.mapNotNull { i -> entry(i, false)?.let { i to it } }
            .sortedWith(compareByDescending<Pair<SdInspection, InspectionEntry>> { it.second.date }.thenBy { rank(it.second) })
        val (newest, plain) = visits.firstOrNull() ?: return null
        val entries = visits.mapIndexed { n, (i, e) -> if (n == 0) (entry(i, true) ?: e) else e }
        val grade = newest.grade?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT)
        return InspectionRecord(AUTHORITY, plain.status, plain.result, plain.result, grade, plain.date, entries, PAGE, null, if (plain.status != null) "RESULT" else "COUNT")
    }

    private fun rank(e: InspectionEntry) = when {
        e.status == InspectionStatus.CLOSED -> 2
        e.result.startsWith("Approved") -> 1
        else -> 0
    }

    companion object {
        const val URL = "https://www.sdfoodinfo.org/restaurants/search.htm"
        const val PAGE = "https://www.sdfoodinfo.org/"
        const val AUTHORITY = "County of San Diego, Department of Environmental Health and Quality (SD Food Info)"

        /** 0.1 mile is 160 m: the county's geocode of a facility can be a block off, and the matcher decides by name plus position or street address. */
        const val MILES = "0.1"
        const val PAGE_COUNT = 40
        const val CAP = 1_500_000L
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

        /** The county's letters: A 90 to 100 (satisfactory), B 80 to 89, C 70 to 79 (SD Food Info help page). */
        fun level(grade: String): InspectionStatus? = when (grade) {
            "A" -> InspectionStatus.PASS
            "B" -> InspectionStatus.CONDITIONAL
            "C" -> InspectionStatus.FAIL
            else -> null
        }

        private fun c6(v: Double) = "%.6f".format(Locale.ROOT, v)
    }
}

/** The sources of this file for the catalog. */
internal fun sanDiegoSources(http: InspectionHttp): List<FoodInspectionSource> = listOf(SanDiegoSource(http))
