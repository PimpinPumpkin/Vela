package app.vela.core.inspect

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * Two keyless JSON services of vendors that hold several counties each. envisionconnect ("press agent"): Columbus (Ohio), Snohomish County (Washington), Anchorage. Sword
 * Solutions: eight counties of Michigan, with Oakland, Wayne and Washtenaw. Neither is given a position we could use safely, so a place matches by name plus street address.
 */
private fun list(body: String?): List<JsonObject> = try {
    (body?.let { Json.parseToJsonElement(it) } as? JsonArray)?.mapNotNull { it as? JsonObject } ?: emptyList()
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw InspectionFetchException("bad json")
}

/** One date with the lines of its violations: the count is the row, the first three lines stand in the newest entry. */
private class Found(val date: String, val kind: String, val lines: List<String>?, val serious: Int, val score: String? = null)

private fun recordOf(authority: String, visits: List<Found>, page: String, usual: Regex): InspectionRecord? {
    val last = visits.firstOrNull() ?: return null
    fun head(v: Found) = when {
        v.score != null -> "Inspection score ${v.score} of 100"
        v.lines == null -> "Inspected"
        else -> countText(v.lines.size, "violation") + (if (v.serious > 0) ", ${v.serious} critical" else "")
    }
    val entries = visits.mapIndexed { i, v ->
        val lines = v.lines.orEmpty()
        val more = if (i > 0 || lines.isEmpty()) "" else ": " + lines.take(3).joinToString("; ") + (if (lines.size > 3) "; and ${lines.size - 3} more" else "")
        InspectionEntry(v.date, (if (v.kind.isEmpty() || usual.containsMatchIn(v.kind)) "" else v.kind + ": ") + head(v) + more, null, v.lines?.size)
    }
    return InspectionRecord(authority, null, head(last), head(last), null, last.date, entries, page, kind = "COUNT")
}

private val USUAL = Regex("""^(?:inspection(?: -|,) )?(?:routine|regular|standard)\b""", RegexOption.IGNORE_CASE)

internal class EnvisionDef(val id: String, val authority: String, val base: String, val agents: List<String>, val area: String, /** A 0 to 100 score of the department (Anchorage); elsewhere the number is penalty points and is not shown. */ val score: Boolean = false)

internal object EnvisionSites {
    val all = listOf(
        EnvisionDef("us-oh-columbus", "Columbus Public Health (Ohio)", "https://col-eco-prod.envisionconnect.com/", listOf("ef9ff3cc-bb31-4aaa-9ebd-b505013d879b", "ba852aaa-ce50-4bb1-93fb-b505012bbe47"), "39049"),
        EnvisionDef("us-wa-snohomish", "Snohomish County Health Department (Washington)", "https://snohomishonline.envisionconnect.com/", listOf("0c75a5fa-3183-4b7c-b28e-a72200ed49a9"), "53061"),
        EnvisionDef("us-ca-ventura", "Ventura County Environmental Health Division (California)", "https://eco.vcrma.org/", listOf("fc6f4cff-629e-4caa-a7b9-aa7200df7bed"), "06111"),
        EnvisionDef("us-ak-anchorage", "Anchorage Health Department (Alaska)", "https://anchorageonline.envisionconnect.com/", listOf("da0e8f78-b3b3-4401-ab82-a84300964cf7"), "02020", score = true),
    )
}

internal class EnvisionSource(private val def: EnvisionDef, private val http: InspectionHttp) : FoodInspectionSource {
    override val id = def.id
    override val openedOnly get() = true
    private val area = UsArea(def.area)
    override fun covers(lat: Double, lng: Double, country: String?) = area.has(lat, lng)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val post = http as? InspectionForm ?: return null
        val street = InspectionMatcher.addressKey(address)?.second ?: return null
        val word = nameWord(name) ?: return null
        val rows = ArrayList<Pair<String, JsonObject>>()
        for (agent in def.agents) {
            val url = def.base + "api/pressAgentClient/searchFacilities?PressAgentOid=" + agent
            var got = list(post.postLarge(url, ask(word, null), "application/json", 1_000_000L))
            if (got.size >= 50) got = list(post.postLarge(url, ask(word, street), "application/json", 1_000_000L)) // the service stops at fifty: a chain is asked with its street
            got.forEach { rows.add(agent to it) }
        }
        val cands = rows.mapIndexedNotNull { i, (_, o) ->
            Premises(o.at("FacilityName").prim() ?: return@mapIndexedNotNull null, listOfNotNull(o.at("Address").prim(), o.at("CityStateZip").prim()).joinToString(", "), Double.NaN, Double.NaN, i.toString())
        }
        val (agent, o) = rows[(matchAlone(name, address, lat, lng, cands) ?: return null).key.toInt()]
        val facility = o.at("FacilityId").prim() ?: return null
        val api = def.base + "api/pressAgentClient/"
        val programs = list(http.get(api + "programs?PressAgentOid=" + agent + "&FacilityId=" + enc(facility)))
        val program = (programs.firstOrNull { it.at("ProgramCategory").prim()?.contains("food", true) == true } ?: programs.firstOrNull())?.at("ProgramId")?.prim() ?: return null
        val rowsOfPlace = list(post.getLargeOrNull(api + "inspections?PressAgentOid=" + agent + "&ProgramId=" + enc(program)))
        return recordOf(def.authority, visits(rowsOfPlace), def.base, USUAL)
    }

    private suspend fun InspectionForm.getLargeOrNull(url: String): String? = (this as? InspectionLargeGet)?.getLarge(url, 1_000_000L) ?: http.get(url)

    internal fun ask(word: String, street: String?): String = buildJsonObject {
        put("FacilityName", "%$word%")
        if (street != null) put("StreetName", "%$street%")
    }.toString()

    private fun visits(rows: List<JsonObject>): List<Found> = rows.mapNotNull { o ->
        val lines = (o["violations"] as? JsonArray)?.mapNotNull { (it as? JsonObject)?.let { v -> v.at("violation_text").prim() ?: v.at("violation_description").prim() }?.take(140) }.orEmpty()
        val n = o.at("score").prim()?.toDoubleOrNull()
        val score = if (def.score && n != null) (if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()) else null
        Found(dayOf(o.at("activity_date")) ?: return@mapNotNull null, o.at("service").prim().orEmpty().lowercase().replaceFirstChar { it.uppercase() }, lines, 0, score)
    }.sortedByDescending { it.date }
}

/** Sword Solutions (swordsolutions.com/inspections): locations by street number and street word, the visits of one, then the violations of its newest inspection. Three requests. */
internal class MichiganSource(private val http: InspectionHttp, private val today: () -> java.time.LocalDate = { java.time.LocalDate.now() }) : FoodInspectionSource {
    override val id = "us-mi-sword"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 41.6, -90.5, 48.3, -82.1) && UsCounties.around(lat, lng).any { it in COUNTIES }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val key = InspectionMatcher.addressKey(address) ?: return null
        for ((number, authority) in UsCounties.around(lat, lng).mapNotNull { COUNTIES[it] }) search(name, address, lat, lng, key, number, authority)?.let { return it }
        return null
    }

    private suspend fun search(name: String, address: String?, lat: Double, lng: Double, key: Pair<String, String>, number: String, authority: String): InspectionRecord? {
        val places = list(http.get(url("get_locations", number, address = "${key.first} %${key.second}%")))
        val cands = places.mapIndexedNotNull { i, o ->
            Premises(o.at("Name").prim() ?: return@mapIndexedNotNull null, listOf("Address", "City", "ZipCode").mapNotNull { o.at(it).prim() }.joinToString(", "), Double.NaN, Double.NaN, i.toString())
        }
        val o = places[(matchAlone(name, address, lat, lng, cands) ?: return null).key.toInt()]
        val all = list(http.get(url("get_inspections", number, o.at("Address").prim().orEmpty(), o.at("Name").prim().orEmpty(), o.at("License").prim().orEmpty())))
            .mapNotNull { v -> Triple(dayOf(v.at("IncidentDate")) ?: return@mapNotNull null, v.at("IncidentType").prim().orEmpty().trim(' ', ':'), v.at("HeaderID").prim() ?: return@mapNotNull null) }
            .filter { !TALK.containsMatchIn(it.second) }.sortedByDescending { it.first }
        // some premises were last seen years ago: such a visit says nothing about today
        val newest = all.firstOrNull()?.takeIf { it.first >= today().minusYears(4).toString() } ?: return null
        val found = list(http.get("$AJAX?action=get_details&header_id=" + enc(newest.third)))
        val lines = found.map { v ->
            val code = v.at("Violation").prim()
            val text = v.at("ViolationCategory").prim()
            if (code != null && text != null && !text.startsWith(code)) "$code $text" else text ?: code ?: "violation"
        }
        val visits = listOf(Found(newest.first, newest.second, lines, found.count { it.at("Critical").prim() == "1" })) + all.drop(1).map { Found(it.first, it.second, null, 0) }
        return recordOf(authority, visits, PAGE, USUAL)
    }

    internal fun url(action: String, county: String, address: String = "", name: String = "", license: String = ""): String =
        "$AJAX?action=$action&County=$county&Address=" + enc(address) + "&City=&License=" + enc(license) + "&Name=" + enc(name) + "&from_date=&to_date=&page=0&type=sword&total=20"

    private companion object {
        const val PAGE = "https://swordsolutions.com/inspections/"
        const val AJAX = "https://swordsolutions.com/wp-admin/admin-ajax.php"

        /** Visits that inspect nothing. */
        val TALK = Regex("""consultation|plan review|new owner|pre-?opening""", RegexOption.IGNORE_CASE)

        /** The county's FIPS code to the vendor's number and the department. */
        val COUNTIES = mapOf(
            "26125" to ("65" to "Oakland County Health Division (Michigan)"), "26163" to ("33" to "Wayne County Environmental Health (Michigan)"),
            "26161" to ("28" to "Washtenaw County Health Department (Michigan)"), "26093" to ("31" to "Livingston County Health Department (Michigan)"),
            "26121" to ("32" to "Public Health Muskegon County (Michigan)"), "26005" to ("38" to "Allegan County Health Department (Michigan)"),
            "26055" to ("40" to "Grand Traverse County Health Department (Michigan)"), "26103" to ("39" to "Marquette County Health Department (Michigan)"),
        )
    }
}

/** The sources of this file for the catalog. */
internal fun countyVendorSources(http: InspectionHttp): List<FoodInspectionSource> = EnvisionSites.all.map { EnvisionSource(it, http) } + MichiganSource(http)
