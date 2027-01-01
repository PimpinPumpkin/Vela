package app.vela.core.inspect

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/*
 * The JSON "public portal" of the healthinspections.us family (the product behind Philadelphia, Washington DC and San Antonio in its older form). The page's own script asks
 * two keyless addresses: `API/index.cfm/search/{"keyword": base64}/<page>` (five premises a page; name and address) and `API/index.cfm/inspectionsData/<id>` (every visit with its
 * violations). Louisiana's whole state (about 32,000 permits, the successor of EatSafe), Rhode Island's, and four single counties. No coordinates: name plus street address.
 */
internal class PortalDef(
    val id: String,
    val authority: String,
    val base: String,
    val area: String,
    /** The search takes several words, each of which may stand in the name or the address (Louisiana, Rhode Island); the others look for one phrase. */
    val words: Boolean = false,
)

internal object PortalSites {
    val all = listOf(
        PortalDef("us-la-ldh", "Louisiana Department of Health", "https://la.healthinspections.us/", "22*", words = true),
        PortalDef("us-ri-doh", "Rhode Island Department of Health", "https://ri.healthinspections.us/ri/", "44*", words = true),
        PortalDef("us-il-champaign", "Champaign-Urbana Public Health District (Illinois)", "https://champaign-il.healthinspections.us/", "17019"),
        PortalDef("us-mo-columbia", "Columbia/Boone County Public Health and Human Services (Missouri)", "https://columbia-mo.healthinspections.us/", "29019"),
        PortalDef("us-in-madison", "Madison County Health Department (Indiana)", "https://madison-in.healthinspections.us/", "18095"),
        PortalDef("us-ca-mendocino", "Mendocino County Environmental Health (California)", "https://mendocino-ca.healthinspections.us/", "06045"),
    )
}

internal class TylerPortalSource(private val def: PortalDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    private val area = UsArea(def.area)
    override fun covers(lat: Double, lng: Double, country: String?) = area.has(lat, lng)

    /** One date of the premises: the kitchens and bars of one restaurant hold a permit each and are visited together, so their violations are one count. */
    internal class Visit(val date: String, val purpose: String, val placard: String?, val violations: List<String>, val critical: Int)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        for (t in terms(name, address)) {
            val list = premises(json(def.base + "API/index.cfm/search/" + enc(query(t)) + "/0") ?: continue)
            val p = matchAlone(name, address, lat, lng, list) ?: continue
            return record(visits(json(def.base + "API/index.cfm/inspectionsData/" + enc(p.key)) ?: return null))
        }
        return null
    }

    private suspend fun json(url: String): JsonElement? {
        val body = http.get(url) ?: return null
        return try {
            Json.parseToJsonElement(body)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
    }

    /** A name alone never matches, so nothing is asked for a place without a street number. */
    internal fun terms(name: String, address: String?): List<String> {
        val key = InspectionMatcher.addressKey(address) ?: return emptyList()
        val word = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.maxByOrNull { it.length }
        return if (def.words) listOfNotNull("${key.first} ${key.second}", word?.let { "$it ${key.first}" }) else listOfNotNull(MhdNetSource.street(address), word)
    }

    internal fun query(term: String): String = "{\"keyword\":\"" + java.util.Base64.getEncoder().encodeToString(term.toByteArray(Charsets.UTF_8)) + "\"}"

    internal fun premises(root: JsonElement): List<Premises> = ((root as? JsonArray) ?: return emptyList()).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        Premises(o.at("name").prim() ?: return@mapNotNull null, o.at("mapAddress").prim()?.replace(Regex("\\s+"), " "), Double.NaN, Double.NaN, o.at("id").prim() ?: return@mapNotNull null)
    }.distinctBy { it.key }

    internal fun visits(root: JsonElement): List<Visit> = ((root as? JsonArray) ?: return emptyList()).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val cols = (o["columns"] as? JsonObject)?.values?.mapNotNull { it.prim() } ?: return@mapNotNull null
        val m = cols.firstNotNullOfOrNull { DAY.find(it) } ?: return@mapNotNull null
        val items = (o["violations"] as? JsonObject)?.values.orEmpty().mapNotNull { v -> (v as? JsonArray)?.mapNotNull { it.prim() }?.takeIf { it.isNotEmpty() && it[0] != "None" } }
        val lines = items.map { v -> (if (v[0].endsWith("Critical Items")) v.getOrNull(1) ?: v[0] else v[0]).take(140) }
        Visit(
            "${m.groupValues[3]}-${m.groupValues[1]}-${m.groupValues[2]}", cols.firstNotNullOfOrNull { it.after("Inspection Purpose:") }.orEmpty(),
            cols.firstNotNullOfOrNull { it.after("Notice Placard:") }, lines, items.count { it[0] == "Critical Items" },
        )
    }.groupBy { it.date }.map { (d, g) -> Visit(d, g.first().purpose, g.firstNotNullOfOrNull { it.placard }, g.flatMap { it.violations }, g.sumOf { it.critical }) }.sortedByDescending { it.date }

    private fun String.after(label: String): String? = if (startsWith(label)) substring(label.length).trim().takeIf { it.isNotEmpty() } else null

    internal fun record(visits: List<Visit>): InspectionRecord? {
        val entries = visits.mapIndexed { i, v ->
            val placard = v.placard?.let { PLACARDS[it.lowercase()] }
            val count = countText(v.violations.size, "violation") + (if (v.critical > 0) ", ${v.critical} critical" else "")
            val more = if (i > 0 || v.violations.isEmpty()) "" else ": " + v.violations.take(3).joinToString("; ") + (if (v.violations.size > 3) "; and ${v.violations.size - 3} more" else "")
            val label = if (v.purpose.isEmpty() || v.purpose.startsWith("Routine", true)) "" else v.purpose + ": "
            InspectionEntry(v.date, placard?.first ?: (label + count + more), placard?.second, v.violations.size)
        }
        val last = visits.firstOrNull() ?: return null
        val status = entries[0].status
        val head = if (status != null) entries[0].result else countText(last.violations.size, "violation") + (if (last.critical > 0) ", ${last.critical} critical" else "")
        return InspectionRecord(def.authority, status, head, head, null, last.date, entries, def.base, kind = if (status == null) "COUNT" else "RESULT")
    }

    private companion object {
        val DAY = Regex("""^(?:Inspection Date:\s*)?(\d{2})-(\d{2})-(\d{4})$""")
        val PLACARDS = mapOf(
            "green" to ("Green placard" to InspectionStatus.PASS), "yellow" to ("Yellow placard" to InspectionStatus.CONDITIONAL), "red" to ("Red placard" to InspectionStatus.CLOSED),
        )
    }
}

/** The sources of this file for the catalog. */
internal fun tylerPortalSources(http: InspectionHttp): List<FoodInspectionSource> = PortalSites.all.map { TylerPortalSource(it, http) }
