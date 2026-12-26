package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * Singapore Food Agency, SAFE grades of licensed food establishments (A, B, C; New for a license under a year old), read from the agency's own
 * track-record page API: one GET per place by the 6-digit postal code of its address (`/api/track-record/search?postal_cd=`). The reply lists every licensed
 * establishment at that postal code with its license's business name, licensee and address; the place matches only when its name AND its house number and
 * street agree through [InspectionMatcher] (a mall holds dozens of tenants under one postal code). A place with no postal code in its address is not asked.
 * A license with a suspension start date is shown as suspended.
 */
internal class SfaSafeSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "sg-sfa-safe"

    /** Singapore's main island and its islets (Johor Bahru and Batam lie outside the box). */
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 1.15, 103.6, 1.48, 104.1)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = POST.findAll(address ?: return null).lastOrNull()?.value ?: return null
        val body = http.get(URL + post) ?: return null
        val root = try {
            Json.parseToJsonElement(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
        val rows = ((root as? JsonObject)?.get("trackRecords") as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return null
        val list = rows.flatMap { o ->
            val addr = o.at("appl_address").prim() ?: return@flatMap emptyList()
            // the licensee ("Marina Bay Sands Pte Ltd") holds many outlets: its name stands for the premises only when the license has no trading name
            listOfNotNull(o.at("business_name").prim() ?: o.at("lic_name").prim()).filter { sameHead(name, it) }.map { Premises(it, streetFirst(addr)?.let { s -> "$s $post" }, Double.NaN, Double.NaN, o.at("ref_no").prim() ?: "") to o }
        }
        val p = InspectionMatcher.match(name, streetFirst(address), LatLng(lat, lng), list.map { it.first }) ?: return null
        return toRecord(list.first { it.first === p }.second)
    }

    /**
     * The first word of each name is in the other. A mall or hotel named in the map's title ("Foura (Gardens By The Bay)", "PS.Cafe Marina Bay Sands") shares
     * every word of the license held under the venue's own name, and is another business.
     */
    internal fun sameHead(place: String, listed: String): Boolean {
        fun words(s: String) = foldWords(s.replace(Regex("[^\\p{L}\\p{N}']+"), " ")).split(' ').filter { it.isNotEmpty() }
        val p = words(place)
        val l = words(listed)
        return p.isNotEmpty() && l.isNotEmpty() && p.first() in l && l.first() in p
    }

    internal fun toRecord(o: JsonObject): InspectionRecord? {
        val grade = o.at("grade").prim() ?: return null
        val sus = o.at("sus_start_date").prim()?.takeIf { it.length >= 8 && it[0].isDigit() }
        val (status, text) = when {
            sus != null -> InspectionStatus.CLOSED to "License suspended"
            grade.equals("A", true) -> InspectionStatus.PASS to "SAFE grade A (good track record, over 3 years)"
            grade.equals("B", true) -> InspectionStatus.PASS to "SAFE grade B (good track record, 1 to 3 years)"
            grade.equals("C", true) -> InspectionStatus.FAIL to "SAFE grade C (major lapse)"
            grade.equals("New", true) -> null to "SAFE grade: new license (under 1 year)"
            else -> return null
        }
        return InspectionRecord(
            "Singapore Food Agency (SFA), SAFE grade", status, text, text, if (grade.length == 1) grade.uppercase() else null, "",
            listOf(InspectionEntry("", text, status, null)), "https://www.sfa.gov.sg/tools-and-resources/track-records", null,
        )
    }

    companion object {
        const val URL = "https://www.sfa.gov.sg/api/track-record/search?postal_cd="
        private val POST = Regex("(?<!\\d)\\d{6}(?!\\d)")
    }
}
