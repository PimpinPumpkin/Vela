package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/*
 * Abu Dhabi's "Zadna Rating" (Abu Dhabi Agriculture and Food Safety Authority): the food safety grade of every inspected food establishment of the emirate, 20,107 on
 * 2026-12-25. The authority shows it in its app, behind the QR sticker on each door and on a public web page (zadnarating.adafsa.gov.ae, no account); this reader sends the web
 * page's own search, one keyless JSON POST with a part of the name (matched in the English and the Arabic name). The reply also carries a phone number and an e-mail address:
 * neither is read. Most rows have a position; the few without one match only by an almost identical name in the area the map's address names.
 */
internal class ZadnaSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "ae-adafsa-zadna"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 22.6, 51.4, 25.4, 56.1) && inPolygon(lat, lng, EMIRATE)

    internal class Row(val en: String?, val ar: String?, val area: String, val lat: Double, val lng: Double, val grade: String, val date: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        for (t in terms(name)) {
            val reply = form.post(URL, body(t), "application/json") ?: continue
            val found = try {
                rows(reply)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw InspectionFetchException("bad json")
            }
            pick(found, name, address, lat, lng)?.let { return toRecord(it, t) }
        }
        return null
    }

    /** The English names are matched on their own, then the Arabic ones: one row offered under two names would look like two branches to the matcher. */
    internal fun pick(rows: List<Row>, name: String, address: String?, lat: Double, lng: Double): Row? {
        val city = InspectionMatcher.cityWords(address)
        val mine = InspectionMatcher.withoutWords(name, city)
        for (lang in listOf(Row::en, Row::ar)) {
            val named = rows.mapIndexedNotNull { i, r -> lang(r)?.let { Premises(it, r.area, r.lat, r.lng, i.toString()) } }
            InspectionMatcher.match(name, address, LatLng(lat, lng), named)?.let { return rows[it.key.toInt()] }
            val where = address?.let { InspectionMatcher.fold(it) } ?: continue
            val here = named.filter { !it.address.isNullOrBlank() && InspectionMatcher.fold(it.address) in where && InspectionMatcher.sameBusiness(mine, it.name) }
            val one = here.singleOrNull()?.takeIf { it.lat.isNaN() && InspectionMatcher.nameSimilarity(mine, InspectionMatcher.withoutWords(it.name, city)) >= 0.9 } ?: continue
            InspectionMatcher.noteMatch(name, one.name, one.address, "area")
            return rows[one.key.toInt()]
        }
        return null
    }

    /** The name without "Restaurant" or "Cafe" at its ends, as typed; then its longest word that is no kind of food place. */
    internal fun terms(name: String): List<String> {
        val w = name.trim().split(Regex("\\s+")).toMutableList()
        while (w.size > 1 && InspectionMatcher.fold(w.last()) in KIND) w.removeAt(w.size - 1)
        while (w.size > 1 && InspectionMatcher.fold(w.first()) in KIND) w.removeAt(0)
        val long = InspectionMatcher.queryWords(name).filter { it.length >= 3 && it !in KIND }.maxByOrNull { it.length }
        return listOfNotNull(w.joinToString(" ").takeIf { it.length >= 3 }, long).distinctBy { it.lowercase() }
    }

    internal fun body(term: String): String = buildJsonObject {
        putJsonObject("dataSourceMetaDto") {
            put("dataSourceType", 3)
            putJsonObject("domainModelEntity") {}
            putJsonObject("smartObject") { put("smartObjectId", 4161); put("refCode", "Array"); put("refId", 13378) }
            putJsonObject("domainModelQuery") {}
            putJsonObject("logicFlow") {}
        }
        putJsonObject("dataSourceParameters") { put("Est_Name", term); put("Est_Name_AR", term) }
        put("dataSourceFilters", JsonNull)
    }.toString()

    internal fun rows(reply: String): List<Row> = ((Json.parseToJsonElement(reply) as? JsonArray) ?: return emptyList()).mapNotNull { e ->
        val o = e as? JsonObject ?: return@mapNotNull null
        val grade = o.at("Rating_Scour_Description").prim()?.takeIf { it in GRADES } ?: return@mapNotNull null
        val la = o.at("y_Latitude").prim()?.toDoubleOrNull() ?: 0.0
        val lo = o.at("X_Latitude").prim()?.toDoubleOrNull() ?: 0.0
        val placed = bbox(la, lo, 22.0, 51.0, 26.5, 57.0)
        Row(
            o.at("Establishment_Name_EN").prim()?.let(::tidy), o.at("Establishment_Name_AR").prim()?.let(::tidy), o.at("Area_Name").prim().orEmpty(),
            if (placed) la else Double.NaN, if (placed) lo else Double.NaN, grade, dayOf(o.at("Routine_Visit_Date")) ?: dayOf(o.at("Rating_Date")) ?: "",
        )
    }

    /** The trade license's name without its legal form and branch: "BROCCOLI PIZZA & PASTA - BRANCH OF ABU DHABI 1" is "BROCCOLI PIZZA & PASTA". */
    internal fun tidy(raw: String): String =
        raw.replace(LEGAL, " ").split(DASH).map { it.trim(' ', '.', ',', '-', '(', ')', '\u0640') }
            .filter { p -> p.any { it.isLetter() } && !TAIL.containsMatchIn(p) }.joinToString(" ").ifEmpty { raw.trim() }

    private fun toRecord(r: Row, term: String): InspectionRecord? {
        val text = "Food safety rating: " + r.grade
        return record(AUTHORITY, listOf(InspectionEntry(r.date, text, GRADES[r.grade], null)), text, r.grade, PAGE + enc(term))
    }

    companion object {
        const val AUTHORITY = "Abu Dhabi Agriculture and Food Safety Authority (Zadna Rating)"
        const val URL = "https://zadnarating.adafsa.gov.ae/zadna-app/api/launcher/publicServices/new/selectResult?currentPage=1&pageSize=40&sitePortalCode=SitePortal_Zadnaratingpublicpages"
        const val PAGE = "https://zadnarating.adafsa.gov.ae/zadna/launcher/publicPage/ZR/Site_Zadna_Rating/SitePortal_Zadnaratingpublicpages/Page_Searchpagepublic/0?input="
        internal val GRADES = mapOf(
            "Excellent" to InspectionStatus.PASS, "Very Good" to InspectionStatus.PASS, "Good" to InspectionStatus.PASS, "Need Improvement" to InspectionStatus.CONDITIONAL,
        )
        private val KIND = setOf(
            "the", "and", "restaurant", "restaurants", "restaurent", "cafe", "cafes", "cafeteria", "refreshment", "refreshments", "coffee", "kitchen", "bakery", "sweets", "food", "grill",
            "pizza", "burger", "abu", "dhabi", "مطعم", "مطاعم", "كافيه", "كافتيريا", "كافتريا", "مقهى", "مخبز", "حلويات",
        )
        private val DASH = Regex("""\s+[-\u2013\u2014ـ]+\s*|\s*[-\u2013\u2014ـ]+\s+""")
        private val LEGAL = Regex("""\b(?:l\s*\.?\s*l\s*\.?\s*c|[os]\s*\.\s*p\s*\.\s*c|opc|spc|w\s*\.?\s*l\s*\.?\s*l)\b\.?|ذ\s*\.?\s*م\s*\.?\s*م\.?|ش\s*\.?\s*ش\s*\.?\s*و\.?""", RegexOption.IGNORE_CASE)
        private val TAIL = Regex("""^(?:.{0,24}\bbranch\b.*|br\b.*|owned by.*|establishment owned.*|sole proprietorship.*|one person company.*|.{0,12}فرع.*|شركة الشخص.*|مؤسسة مملوكة.*)$""", RegexOption.IGNORE_CASE)

        /** The emirate's outline with its waters (OpenStreetMap relation 3766481, simplified), so that Dubai asks nothing. */
        private val EMIRATE = listOf(
            24.39 to 51.42, 24.27 to 51.59, 24.13 to 51.59, 22.94 to 52.58, 22.63 to 55.14, 22.71 to 55.21, 23.11 to 55.23, 23.63 to 55.57, 23.94 to 55.49, 24.06 to 55.73,
            24.01 to 55.83, 24.07 to 56.02, 24.22 to 55.95, 24.23 to 55.75, 24.33 to 55.83, 24.53 to 55.76, 24.67 to 55.84, 24.79 to 55.82, 24.65 to 55.52, 24.62 to 55.33,
            24.66 to 55.20, 24.87 to 55.02, 24.91 to 54.89, 25.07 to 54.71, 25.36 to 52.88, 25.00 to 52.35, 24.77 to 51.83, 24.55 to 51.57,
        )
    }
}
