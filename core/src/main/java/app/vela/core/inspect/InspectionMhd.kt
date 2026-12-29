package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * MyHealthDepartment (inspections.myhealthdepartment.com) hosts the public inspection sites of many health departments behind one keyless JSON
 * search (the same POST the Tennessee reader uses): the jurisdiction is the "path" of its site. One entry per jurisdiction says what that site
 * publishes: a 0 to 100 score only (shown as the authority's own number, neutral, never a grade of ours), or an outcome word of its own.
 */
internal class MhdDef(
    val id: String,
    val authority: String,
    val path: String,
    /** south, west, north, east. */
    val box: List<Double>,
    /** SCORE (the number is the whole result, neutral) or WORD (the outcome word in [field]). */
    val mode: String,
    val field: String = "",
    /** More rectangles (south, west, north, east) of the same jurisdiction, for a county that wraps a city served by another source. */
    val more: List<List<Double>> = emptyList(),
    /** WORD mode: an outcome word that is not in the known list is shown as the authority wrote it with no level, instead of dropping the visit. */
    val openWords: Boolean = false,
)

internal object MhdSites {
    val all = listOf(
        // Adams and Arapahoe counties run their own site (word "Pass" on every sampled row), asked before the statewide Colorado entry below. Boxes are the counties' OpenStreetMap
        // extents (relations 1411346 and 1411351), cut to leave the City and County of Denver (which stays with the statewide entry) and Boulder out.
        MhdDef("us-co-adams", "Adams County Health Department (Colorado)", "adcogoveh", listOf(39.80, -105.0533, 40.0014, -104.86), "WORD", "result", listOf(listOf(39.915, -104.86, 40.0014, -103.7056)), true),
        MhdDef("us-co-arapahoe", "Arapahoe County Public Health (Colorado)", "acph", listOf(39.5635, -104.88, 39.7408, -103.7064), "WORD", "result", listOf(listOf(39.5635, -105.0599, 39.652, -104.88)), true),
        MhdDef("us-tx-dallas", "City of Dallas Environmental Health (Texas)", "dallas", listOf(32.60, -97.05, 33.05, -96.45), "SCORE"),
        MhdDef("us-or-multnomah", "Multnomah County Environmental Health (Oregon)", "multco-eh", listOf(45.43, -122.95, 45.75, -121.95), "SCORE"),
        MhdDef("us-co-cdphe", "Colorado Department of Public Health and Environment (counties it serves)", "colorado", listOf(36.99, -109.06, 41.00, -102.04), "WORD", "scoreDisplay"),
        MhdDef("us-co-elpaso", "El Paso County Public Health (Colorado)", "epcph", listOf(38.43, -105.05, 39.13, -104.30), "WORD", "result"),
        MhdDef("us-or-linn", "Linn County Public Health (Oregon)", "or-linn-county", listOf(44.20, -123.20, 44.85, -121.75), "SCORE"),
        MhdDef("us-or-douglas", "Douglas Public Health Network (Oregon)", "or-douglas-county", listOf(42.95, -124.20, 43.95, -122.15), "SCORE"),
        MhdDef("us-or-klamath", "Klamath County Public Health (Oregon)", "or-klamath-county", listOf(41.95, -122.30, 43.40, -120.00), "SCORE"),
        MhdDef("us-or-josephine", "Josephine County Public Health (Oregon)", "or-josephine-county", listOf(42.00, -124.05, 42.85, -123.00), "SCORE"),
        MhdDef("us-or-lincoln", "Lincoln County Public Health (Oregon)", "or-lincoln-county", listOf(44.20, -124.15, 45.05, -123.40), "SCORE"),
        MhdDef("us-or-umatilla", "Umatilla and Morrow Counties Public Health (Oregon)", "or-umatilla-morrow-county", listOf(45.15, -120.05, 46.00, -118.00), "SCORE"),
        MhdDef("us-or-yamhill", "Yamhill County Public Health (Oregon)", "or-yamhill-county", listOf(44.95, -123.65, 45.50, -122.85), "SCORE"),
        MhdDef("us-or-polk", "Polk County Public Health (Oregon)", "or-polk-county", listOf(44.65, -123.80, 45.15, -122.85), "SCORE"),
        MhdDef("us-or-columbia", "Columbia County Public Health (Oregon)", "or-columbia-county", listOf(45.45, -123.25, 46.00, -122.75), "SCORE"),
        MhdDef("us-or-coos", "Coos Health and Wellness (Oregon)", "or-coos-county", listOf(42.55, -124.60, 43.60, -123.50), "SCORE"),
        MhdDef("us-or-clatsop", "Clatsop County Public Health (Oregon)", "or-clatsop-county", listOf(45.60, -124.15, 46.30, -123.35), "SCORE"),
        MhdDef("us-or-tillamook", "Tillamook County Community Health (Oregon)", "or-tillamook-county", listOf(45.05, -124.15, 45.95, -123.40), "SCORE"),
        MhdDef("us-or-union", "Union County Public Health (Oregon)", "or-union-county", listOf(44.95, -118.60, 45.80, -117.35), "SCORE"),
        MhdDef("us-or-jefferson", "Jefferson County Public Health (Oregon)", "or-jefferson-county", listOf(44.15, -121.80, 45.00, -120.50), "SCORE"),
        MhdDef("us-or-northcentral", "North Central Public Health District (Oregon)", "or-north-central-public-health", listOf(44.85, -121.70, 45.75, -119.80), "SCORE"),
        MhdDef("us-or-benton", "Benton County Environmental Health (Oregon)", "or-benton-county", listOf(44.28, -123.60, 44.76, -123.10), "SCORE"),
        MhdDef("us-tx-fortbend", "Fort Bend County Health and Human Services (Texas)", "fbceh", listOf(29.35, -96.00, 29.85, -95.45), "SCORE"),
        MhdDef("us-nc-union", "Union County Public Health (North Carolina)", "ucnc", listOf(34.70, -80.80, 35.25, -80.25), "SCORE"),
        MhdDef("us-nj-somerset", "Somerset County Department of Health (New Jersey)", "scdoh", listOf(40.35, -74.90, 40.70, -74.35), "SCORE"),
        MhdDef("us-nd-firstdistrict", "First District Health Unit (North Dakota)", "firstdistrict", listOf(47.60, -102.60, 49.00, -99.00), "SCORE"),
        MhdDef("us-az-santacruz", "Santa Cruz County Health Services (Arizona)", "az-santa-cruz", listOf(31.33, -111.60, 31.75, -110.45), "SCORE"),
        MhdDef("us-ut-central", "Central Utah Public Health Department (Utah)", "utah-centralutah-county", listOf(38.30, -113.95, 39.85, -110.80), "SCORE"),

        MhdDef("us-tx-amarillo", "Amarillo Public Health District (Texas)", "aaphd", listOf(34.95, -102.00, 35.40, -101.60), "SCORE"),
        MhdDef("us-tx-tarrant", "Tarrant County Public Health (Texas)", "tarrant", listOf(32.55, -97.55, 33.00, -97.03), "SCORE"),
        MhdDef("us-tx-plano", "City of Plano Health Department (Texas)", "plano", listOf(32.97, -96.86, 33.12, -96.60), "SCORE"),
        MhdDef("us-or-clackamas", "Clackamas County Public Health (Oregon)", "or-clackamas-county", listOf(45.07, -122.90, 45.47, -121.70), "SCORE"),
        MhdDef("us-or-washington", "Washington County Public Health (Oregon)", "or-washington-county", listOf(45.37, -123.20, 45.65, -122.75), "SCORE"),
        MhdDef("us-or-lane", "Lane County Public Health (Oregon)", "or-lane-county", listOf(43.45, -124.15, 44.35, -121.80), "SCORE"),
        MhdDef("us-or-marion", "Marion County Public Health (Oregon)", "or-marion-county", listOf(44.65, -123.20, 45.25, -122.20), "SCORE"),
        MhdDef("us-or-deschutes", "Deschutes County Public Health (Oregon)", "or-deschutes-county", listOf(43.60, -122.00, 44.30, -120.90), "SCORE"),
        MhdDef("us-or-jackson", "Jackson County Public Health (Oregon)", "or-jackson-county", listOf(42.00, -123.20, 42.85, -122.00), "SCORE"),
        MhdDef("us-mo-christian", "Christian County Health Department (Missouri)", "christian", listOf(36.8093, -93.6094, 37.0983, -92.9026), "SCORE"), // OpenStreetMap relation 1180472 extent
        MhdDef("us-mo-stlouis", "St. Louis County Department of Public Health (Missouri)", "mo-stlouis", listOf(38.40, -90.75, 38.82, -90.10), "WORD", "scoreDisplay"),
        MhdDef("us-ga-dph", "Georgia Department of Public Health", "georgia-georgia-department-of-public-health", listOf(30.35, -85.61, 35.00, -80.84), "WORD", "scoreDisplay"),
        MhdDef("us-ga-gwinnett", "Gwinnett, Newton and Rockdale Health District (Georgia)", "gwinnett", listOf(33.50, -84.25, 34.12, -83.60), "WORD", "scoreDisplay"),
        MhdDef("us-wa-clark", "Clark County Public Health (Washington)", "clarkcountywa", listOf(45.43, -122.90, 45.88, -121.98), "WORD", "scoreDisplay"),
        MhdDef("us-ca-orange", "Orange County Health Care Agency (California)", "orange-county", listOf(33.38, -118.12, 33.95, -117.40), "WORD", "result"),
        MhdDef("us-ca-placer", "Placer County Environmental Health (California)", "pchd", listOf(38.71, -121.48, 39.32, -119.99), "WORD", "InspectionOutcome", openWords = true),
        MhdDef("us-co-larimer", "Larimer County Department of Health (Colorado)", "larimer-county-health", listOf(40.25, -106.00, 41.00, -104.95), "WORD", "scoreDisplay"),
        MhdDef("us-co-weld", "Weld County Department of Public Health (Colorado)", "weldcounty", listOf(39.95, -105.07, 41.00, -103.65), "WORD", "scoreDisplay"),
        MhdDef("us-co-mesa", "Mesa County Public Health (Colorado)", "mesacountyco", listOf(38.50, -109.06, 39.60, -107.30), "WORD", "scoreDisplay"),
        MhdDef("us-co-pueblo", "Pueblo Department of Public Health and Environment (Colorado)", "pueblo", listOf(37.80, -105.05, 38.50, -103.70), "WORD", "scoreDisplay"),
    )
}

internal class MhdSource(
    private val def: MhdDef,
    private val http: InspectionHttp,
    private val newest: () -> String = { java.time.LocalDate.now().plusDays(1).toString() },
) : FoodInspectionSource {
    override val id = def.id
    override fun covers(lat: Double, lng: Double, country: String?) = (listOf(def.box) + def.more).any { bbox(lat, lng, it[0], it[1], it[2], it[3]) }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        for (term in terms(name, address)) {
            val body = form.post(URL, searchBody(term), "application/json") ?: continue
            val list = try {
                parse(Json.parseToJsonElement(body))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw InspectionFetchException("bad json")
            }
            val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list.map { it.first }) ?: continue
            return list.first { it.first === p }.second
        }
        return null
    }

    /** The site matches a phrase inside names and addresses and returns 25 rows at most: the house number with its street word first (a chain's many branches cannot crowd it out), then the full name, then its longest word. */
    internal fun terms(name: String, address: String?): List<String> {
        val key = InspectionMatcher.addressKey(address)?.let { it.first + " " + it.second }
        val word = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.maxByOrNull { it.length }
        return listOfNotNull(key?.takeIf { it.length >= 4 }, name.trim().takeIf { it.length >= 3 }, word).distinct()
    }

    internal fun searchBody(term: String): String =
        buildJsonObject {
            put("task", "searchInspections")
            put("data", buildJsonObject { put("path", def.path); put("searchStr", term) })
        }.toString()

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> {
        val limit = newest()
        val page = "https://inspections.myhealthdepartment.com/" + def.path
        return ((root as? JsonArray) ?: return emptyList()).mapNotNull { it as? JsonObject }
            .filter { it.at("programName").prim()?.contains("food", ignoreCase = true) == true }
            .groupBy { it.at("permitID").prim() ?: "" }.filterKeys { it.isNotEmpty() }
            .mapNotNull { (key, rs) ->
                val entries = rs.mapNotNull { o ->
                    val d = dayOf(o.at("inspectionDate")) ?: return@mapNotNull null
                    if (d > limit) return@mapNotNull null
                    entry(o, d)
                }
                val last = entries.maxByOrNull { it.date } ?: return@mapNotNull null
                val first = rs.first()
                val addr = listOf("addressLine1", "city", "zip").mapNotNull { first.at(it).prim() }.joinToString(" ").takeIf { it.isNotEmpty() }
                val kind = if (def.mode == "SCORE" || (def.openWords && last.status == null)) "COUNT" else "RESULT"
                val rec = record(def.authority, entries, last.result, null, page)?.copy(kind = kind) ?: return@mapNotNull null
                Premises(first.at("establishmentName").prim() ?: return@mapNotNull null, addr, Double.NaN, Double.NaN, key) to rec
            }
    }

    private fun entry(o: JsonObject, d: String): InspectionEntry? {
        if (def.mode == "SCORE") {
            val n = o.at("score").prim()?.toDoubleOrNull() ?: return null
            val shown = if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()
            return InspectionEntry(d, "Inspection score $shown of 100", null, null)
        }
        val raw = o.at(def.field).prim() ?: return null
        val folded = foldWords(raw)
        val st = WORDS[folded] ?: return if (def.openWords) InspectionEntry(d, raw.trim(), null, null) else null
        val letter = folded.length == 1
        val title = when {
            letter -> "Grade " + raw.trim().uppercase()
            "placard" in folded -> raw.trim()
            st == InspectionStatus.CONDITIONAL -> "Reinspection required"
            st == InspectionStatus.PASS -> "Passed inspection"
            st == InspectionStatus.FAIL -> "Failed inspection"
            else -> raw
        }
        return InspectionEntry(d, title, st, null)
    }

    companion object {
        const val URL = "https://inspections.myhealthdepartment.com/"
        private val WORDS = mapOf(
            "pass" to InspectionStatus.PASS, "passed" to InspectionStatus.PASS, "a" to InspectionStatus.PASS, "b" to InspectionStatus.CONDITIONAL, "c" to InspectionStatus.FAIL,
            "green placard" to InspectionStatus.PASS, "yellow placard" to InspectionStatus.CONDITIONAL, "red placard" to InspectionStatus.CLOSED,
            "reinspection" to InspectionStatus.CONDITIONAL,
            "re-inspection required" to InspectionStatus.CONDITIONAL, "reinspection required" to InspectionStatus.CONDITIONAL,
            "fail" to InspectionStatus.FAIL, "failed" to InspectionStatus.FAIL, "closed" to InspectionStatus.CLOSED, "closure" to InspectionStatus.CLOSED,
        )
    }
}
