package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.util.Locale

/*
 * Harris County, Texas, outside the City of Houston's own program: the Harris County Public Health food service permit portal. Three keyless calls
 * at most per place: one establishment search (a name word plus the place's ZIP code, six rows), the matched establishment's inspections, and, only when the newest
 * visit has demerits, that visit's violations. The establishments' coordinates are mostly null, so a place matches on name plus street address (and the ZIP the
 * search was asked with); a position is used only for the rows that have one. The establishment reply also carries the owner's name, phone number and e-mail
 * address: the models below have no field for any of them, so they are never read, kept, logged or shown.
 * The score is 100 minus the demerits of the visit; the authority publishes no grade, so the row is the score as a neutral fact, and a visit that required a closure
 * is shown at the closed level. A place that lies in the City of Houston's program has no record here: the match finds nothing and no row is shown.
 */
@Serializable
internal class HcEstablishment(
    val serviceType: String? = null, val documentId: String? = null, val name: String? = null, val address: String? = null,
    val city: String? = null, val zip: String? = null, val status: String? = null,
    val latitude: Double? = null, val longitude: Double? = null, val lastCompletedInspectionDate: String? = null,
)

@Serializable
internal class HcSearch(val data: List<HcEstablishment> = emptyList())

@Serializable
internal class HcInspection(
    val number: String? = null, val date: String? = null, val type: String? = null, val status: String? = null,
    val score: Double? = null, val isClosureRequired: String? = null,
)

@Serializable
internal class HcViolation(
    val complianceResult: String? = null, val numberOfDemerits: Double? = null, val shortDescription: String? = null, val violationDescription: String? = null,
)

internal class HarrisCountySource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "us-tx-harris"

    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 29.50, -95.96, 30.17, -94.90)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        // a name alone is never enough: the street number and street must be there to agree with
        if (InspectionMatcher.addressKey(address) == null) return null
        val word = searchWord(name) ?: return null
        val zip = address?.let { ZIP.findAll(it).lastOrNull()?.value }
        val inZip = establishments(form.post(SEARCH_URL, searchBody(word, zip), "application/json") ?: return null)
        val at = LatLng(lat, lng)
        val p = InspectionMatcher.match(name, address, at, premises(inZip))
            ?.takeIf { p -> zip == null || inZip.first { it.documentId == p.key }.zip?.trim()?.take(5).let { it == null || it == zip } }
            ?: (if (zip != null) underAnotherZip(form, word, name, address!!, at) else null) ?: return null
        val inspections = inspections(http.get(INSPECTIONS_URL + enc(p.key)) ?: return null)
        val newest = inspections.firstOrNull() ?: return null
        val found3 = if (newest.score != null && newest.score < 100.0 && newest.number != null) violations(http.get(VIOLATIONS_URL + enc(newest.number)) ?: "[]") else emptyList()
        return record(p.key, inspections, found3)
    }

    private fun premises(list: List<HcEstablishment>) = list.map { e ->
        Premises(e.name!!.trim(), listOfNotNull(e.address?.trim(), e.city?.trim(), listOfNotNull("TX", e.zip?.trim()).joinToString(" ")).joinToString(", "), e.latitude ?: Double.NaN, e.longitude ?: Double.NaN, e.documentId!!)
    }

    /**
     * The county files a place on the edge of a ZIP code under the next one (13255 Jones Rd is 77429 there and 77070 on the map), so it is asked once more by the house number. The
     * street address must agree then, the city too, and only one establishment may be left.
     */
    private suspend fun underAnotherZip(form: InspectionForm, word: String, name: String, address: String, at: LatLng): Premises? {
        val number = InspectionMatcher.addressKey(address)?.first?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() } ?: return null
        val same = premises(establishments(form.post(SEARCH_URL, numberBody(word, number), "application/json") ?: return null))
            .filter { p -> InspectionMatcher.sameAddress(address, p.address) && p.address?.split(", ")?.getOrNull(1)?.let { address.contains(it, ignoreCase = true) } == true }
        return InspectionMatcher.match(name, address, at, same)?.takeIf { same.count { o -> InspectionMatcher.sameBusiness(name, o.name) } == 1 }
    }

    internal fun numberBody(word: String, number: String): String =
        """{"skip":0,"take":6,"requireTotalCount":true,"filter":[["name","contains","${word.replace("\\", "").replace("\"", "")}"],"and",["address","contains","$number"]]}"""

    /** The longest word of the name of three letters or more, letters only: the search box matches a part of the name. */
    internal fun searchWord(name: String): String? =
        partWords(name).map { w -> w.filter { it.isLetter() } }.filter { it.length >= 3 }.maxByOrNull { it.length }

    internal fun searchBody(word: String, zip: String?): String {
        val w = word.replace("\\", "").replace("\"", "")
        val filter = if (zip != null) """[["name","contains","$w"],"and",["zip","contains","$zip"]]""" else """["name","contains","$w"]"""
        return """{"skip":0,"take":6,"requireTotalCount":true,"filter":$filter}"""
    }

    /** The active establishments of a search reply that have what matching needs. */
    internal fun establishments(body: String): List<HcEstablishment> {
        val reply = try {
            JSON.decodeFromString<HcSearch>(body)
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad json")
        }
        return reply.data.filter { !it.name.isNullOrBlank() && !it.documentId.isNullOrBlank() && it.status.equals("Active", true) }
    }

    /** The completed visits that have a score, newest first. */
    internal fun inspections(body: String): List<HcInspection> {
        val list = try {
            JSON.decodeFromString<List<HcInspection>>(body)
        } catch (e: IllegalArgumentException) {
            throw InspectionFetchException("bad json")
        }
        return list.filter { it.score != null && day(it.date) != null && (it.status == null || it.status.equals("Complete", true)) }.sortedByDescending { day(it.date) }
    }

    /** The items out of compliance, the heaviest demerits first. */
    internal fun violations(body: String): List<String> {
        val list = try {
            JSON.decodeFromString<List<HcViolation>>(body)
        } catch (e: IllegalArgumentException) {
            return emptyList() // the visit's score stands without its text
        }
        return list.filter { it.complianceResult.equals("Out", true) }.sortedByDescending { it.numberOfDemerits ?: 0.0 }
            .mapNotNull { (it.shortDescription ?: it.violationDescription)?.trim()?.takeIf { s -> s.isNotEmpty() } }
    }

    internal fun record(key: String, visits: List<HcInspection>, found: List<String>): InspectionRecord? {
        val entries = visits.mapIndexed { n, v ->
            val score = num(v.score!!)
            val closed = v.isClosureRequired.equals("true", true)
            val text = (if (closed) "Closure required, inspection score $score of 100" else "Inspection score $score of 100") +
                if (n == 0 && found.isNotEmpty()) ": " + found.take(3).joinToString("; ") + (if (found.size > 3) "; and ${found.size - 3} more" else "") else ""
            InspectionEntry(day(v.date)!!, text, if (closed) InspectionStatus.CLOSED else null, if (n == 0 && found.isNotEmpty()) found.size else null)
        }
        val newest = entries.firstOrNull() ?: return null
        val plain = if (newest.status == InspectionStatus.CLOSED) "Closure required, inspection score ${num(visits[0].score!!)} of 100" else "Inspection score ${num(visits[0].score!!)} of 100"
        return InspectionRecord(
            AUTHORITY, newest.status, plain, plain, num(visits[0].score!!), newest.date, entries, PAGE, null, if (newest.status != null) "RESULT" else "COUNT",
        )
    }

    companion object {
        const val BASE = "https://secureweb.hcphtx.org/fspportal/api/"
        const val SEARCH_URL = BASE + "establishment/search"
        const val INSPECTIONS_URL = BASE + "inspection/get-inspections-for-establishment?id="
        const val VIOLATIONS_URL = BASE + "inspection/get-violations-for-inspection?id="
        const val PAGE = "https://secureweb.hcphtx.org/fspportal/home"
        const val AUTHORITY = "Harris County Public Health, Environmental Public Health Division"
        private val ZIP = Regex("(?<!\\d)\\d{5}(?!\\d)")
        private val JSON = Json { ignoreUnknownKeys = true; isLenient = true; coerceInputValues = true }

        private fun num(d: Double) = if (d % 1.0 == 0.0) d.toLong().toString() else String.format(Locale.ROOT, "%s", d)
    }
}

/** The sources of this file for the catalog. */
internal fun harrisCountySources(http: InspectionHttp): List<FoodInspectionSource> = listOf(HarrisCountySource(http))
