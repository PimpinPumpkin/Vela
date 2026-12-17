package app.vela.core.inspect

import app.vela.core.model.LatLng
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/*
 * Alberta Health Services, the province-wide Environmental Public Health inspection portal (a Power Pages site, no sign-in). The public list page
 * holds the grid's own secure configuration and the data URL; a small token document gives the anti-forgery token the grid request sends as a header;
 * both are fetched once and kept in memory [SESSION_MS] (the session cookie is the transport's, in memory per host). A place is then one grid search,
 * one history request for the matched facility and, only when the newest visit was not "No Action Required", one request for that visit's violations:
 * at most three requests per place after the session is set up. The grid searches names and addresses by phrase, 25 rows a page, so a place whose
 * address carries a postal code is searched by that code (a handful of facilities share one) and any other place by the first two words of its name.
 * The authority publishes the action taken after each visit and the violations found, and no grade: "No Action Required" is a pass, a closure or an
 * order is a closure or a fail, and every other wording (follow-up required, violations cited) is shown as the authority wrote it with no level.
 */
internal class AhsSource(private val http: InspectionHttp, private val clock: () -> Long = System::currentTimeMillis) : FoodInspectionSource {
    override val id = "ca-ab-ahs"
    override fun covers(lat: Double, lng: Double, country: String?) = inAlberta(lat, lng) && inCountry(lat, lng, "CA")

    private class Session(val config: String, val sort: String, val getUrl: String, val token: String, val at: Long)

    private val lock = Mutex()
    private var session: Session? = null

    internal class Facility(val id: String, val name: String, val address: String)

    internal class Visit(val id: String, val date: String, val action: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val other = OpenWarningSource.provinceOf(address)
        if (other != null && other != "AB") return null
        val text = searchText(name, address) ?: return null
        val facilities = facilities(grid(text))
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), facilities.map { Premises(it.name, it.address, Double.NaN, Double.NaN, it.id) }) ?: return null
        val visits = visits(http.get(BASE + "/getlast3yearsinspectionsbyfacilityid/?facilityid=" + enc(p.key) + "&&facilitygroup=Food") ?: return null)
        val newest = visits.firstOrNull() ?: return null
        var found = emptyList<Violation>()
        if (!newest.action.equals("No Action Required", ignoreCase = true)) {
            found = try {
                violations(http.get(BASE + "/getviolationsandcommentsbyinspectionid/?inspectionid=" + enc(newest.id)) ?: "")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emptyList() // the visit's result stands without its text
            }
        }
        return record(p.key, visits, found)
    }

    /** The postal code of the address when it has one (the facility list is searched by it), else the first two words of the name before any branch suffix. */
    internal fun searchText(name: String, address: String?): String? {
        address?.uppercase()?.let { a -> POSTAL.find(a)?.let { return it.groupValues[1] + " " + it.groupValues[2] } }
        val base = name.substringBefore(" - ").substringBefore(" – ").substringBefore("(")
        return InspectionMatcher.queryWords(base).filter { it.length >= 2 }.take(2).joinToString(" ").ifEmpty { null }
    }

    /** One grid search; an empty answer means the token or cookie was refused, so the session is made again once. */
    private suspend fun grid(text: String): String {
        val form = http as? InspectionForm ?: throw InspectionFetchException("no form")
        for (attempt in 0..1) {
            val s = session(force = attempt > 0)
            val body = buildJsonObject {
                put("base64SecureConfiguration", s.config)
                put("sortExpression", s.sort)
                put("search", text)
                put("page", 1)
                put("pageSize", 25)
                put("filter", JsonNull)
                put("metaFilter", JsonNull)
                put("timezoneOffset", 420)
                put("customParameters", JsonArray(emptyList()))
            }.toString()
            val reply = form.postWith(
                BASE + s.getUrl, body, "application/json; charset=UTF-8",
                mapOf("__RequestVerificationToken" to s.token, "X-Requested-With" to "XMLHttpRequest"), GRID_CAP,
            )
            if (!reply.isNullOrBlank()) return reply
        }
        throw InspectionFetchException("grid refused")
    }

    /** The grid configuration and the anti-forgery token, fetched once per [SESSION_MS]. */
    private suspend fun session(force: Boolean): Session = lock.withLock {
        val s = session
        if (!force && s != null && clock() - s.at < SESSION_MS) return@withLock s
        val url = "$BASE/inspections/all/"
        val page = (if (http is InspectionLargeGet) http.getLarge(url, PAGE_CAP) else http.get(url)) ?: throw InspectionFetchException("no list page")
        val tagAt = page.indexOf("entity-grid entitylist").takeIf { it >= 0 } ?: throw InspectionFetchException("no grid")
        val tag = page.substring(tagAt, page.indexOf('>', tagAt).takeIf { it > tagAt } ?: throw InspectionFetchException("no grid"))
        val layouts = attr(tag, "data-view-layouts") ?: throw InspectionFetchException("no layout")
        val getUrl = attr(tag, "data-get-url") ?: throw InspectionFetchException("no data url")
        val layout = try {
            (Json.parseToJsonElement(String(java.util.Base64.getDecoder().decode(layouts), Charsets.UTF_8)) as JsonArray)[0] as JsonObject
        } catch (e: Exception) {
            throw InspectionFetchException("bad layout")
        }
        val config = layout.str("Base64SecureConfiguration") ?: throw InspectionFetchException("no config")
        val token = TOKEN.find(http.get("$BASE/_layout/tokenhtml") ?: throw InspectionFetchException("no token"))?.groupValues?.get(1) ?: throw InspectionFetchException("no token")
        Session(config, layout.str("SortExpression") ?: "name ASC", getUrl, token, clock()).also { session = it }
    }

    private fun attr(tag: String, name: String): String? = Regex("""$name\s*=\s*"([^"]*)"""").find(tag)?.groupValues?.get(1)

    /** The food facilities of a grid reply (the same list holds pools and personal services shops). */
    internal fun facilities(reply: String): List<Facility> {
        val root = try {
            Json.parseToJsonElement(reply) as? JsonObject
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        } ?: throw InspectionFetchException("bad json")
        return (root["Records"] as? JsonArray)?.mapNotNull { it as? JsonObject }?.mapNotNull { r ->
            val id = r.str("Id") ?: return@mapNotNull null
            val a = HashMap<String, String>()
            for (x in (r["Attributes"] as? JsonArray).orEmpty()) {
                val o = x as? JsonObject ?: continue
                val v = o.str("DisplayValue") ?: o.str("Value") ?: continue
                a[o.str("Name") ?: continue] = v
            }
            if (a["fs_facilitygroup"] != "Food") return@mapNotNull null
            val line = a["address1_line1"] ?: return@mapNotNull null
            val where = listOfNotNull(a["address1_city"], listOfNotNull(a["address1_stateorprovince"], a["address1_postalcode"]).joinToString(" ").ifEmpty { null }).joinToString(", ")
            Facility(id, a["name"] ?: return@mapNotNull null, listOf(line, where).filter { it.isNotEmpty() }.joinToString(", "))
        } ?: emptyList()
    }

    /** The visits of a history reply, newest first. */
    internal fun visits(reply: String): List<Visit> {
        val list = try {
            ((Json.parseToJsonElement(reply) as? JsonObject)?.get("results") as? JsonArray) ?: throw InspectionFetchException("bad json")
        } catch (e: InspectionFetchException) {
            throw e
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
        return list.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val date = isoDay(o.str("inspectiondate") ?: return@mapNotNull null) ?: return@mapNotNull null
            Visit(o.str("inspectionid") ?: return@mapNotNull null, date, htmlText(o.str("actiontaken") ?: return@mapNotNull null))
        }.sortedByDescending { it.date }
    }

    internal class Violation(val text: String, val critical: Boolean)

    internal fun violations(reply: String): List<Violation> {
        val list = (Json.parseToJsonElement(reply) as? JsonObject)?.get("results") as? JsonArray ?: return emptyList()
        return list.mapNotNull { it as? JsonObject }.mapNotNull { o ->
            val comment = o.str("responsecomment")?.substringBefore("<br")?.let { htmlText(it) }?.takeIf { it.isNotEmpty() }
            val text = comment ?: o.str("question")?.let { htmlText(it).replace(Regex("^\\d+\\.\\s*"), "") } ?: return@mapNotNull null
            Violation(text.take(160), o.str("critical").equals("Yes", ignoreCase = true))
        }
    }

    /** "No Action Required" passes; a closure is closed and an order fails; any other wording (follow-up, violations cited) has no level. */
    internal fun level(action: String): InspectionStatus? {
        val a = action.lowercase()
        return when {
            a.trim() == "no action required" -> InspectionStatus.PASS
            "clos" in a -> InspectionStatus.CLOSED
            "order" in a -> InspectionStatus.FAIL
            else -> null
        }
    }

    internal fun record(facility: String, visits: List<Visit>, found: List<Violation>): InspectionRecord? {
        val newest = visits.firstOrNull() ?: return null
        val entries = visits.mapIndexed { i, v ->
            if (i == 0 && found.isNotEmpty()) {
                val text = found.take(3).joinToString("; ") { (if (it.critical) "Critical: " else "") + it.text }
                InspectionEntry(v.date, v.action + ": " + text + if (found.size > 3) "; and ${found.size - 3} more" else "", level(v.action), found.size)
            } else {
                InspectionEntry(v.date, v.action, level(v.action), null)
            }
        }
        val status = level(newest.action)
        return InspectionRecord(
            AUTHORITY, status, newest.action, newest.action, null, newest.date, entries, "$BASE/facilitydetails/?id=$facility", null, if (status != null) "RESULT" else "COUNT",
        )
    }

    private fun isoDay(s: String): String? {
        val m = DAY.find(s) ?: return null
        val month = MONTHS.indexOf(m.groupValues[1].lowercase().take(3)) + 1
        if (month == 0) return null
        return "%s-%02d-%02d".format(java.util.Locale.ROOT, m.groupValues[3], month, m.groupValues[2].toInt())
    }

    companion object {
        const val BASE = "https://ephisahs.microsoftcrmportals.com"
        const val AUTHORITY = "Alberta Health Services, Environmental Public Health"
        const val SESSION_MS = 20L * 60 * 1000
        const val GRID_CAP = 3_000_000L
        const val PAGE_CAP = 1_500_000L
        private val POSTAL = Regex("""\b(T\d[A-Z])\s?(\d[A-Z]\d)\b""")
        private val TOKEN = Regex("""__RequestVerificationToken"[^>]*value="([^"]+)"""")
        private val DAY = Regex("""([A-Za-z]{3,9})\s+(\d{1,2}),\s*(\d{4})""")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")

        /** The Rockies border as (latitude, longitude) points, generous to the Alberta side; north of the last point the border is the meridian -120. */
        private val WEST = listOf(49.0 to -114.1, 51.4 to -116.4, 52.9 to -118.5, 53.1 to -119.2, 54.0 to -120.0)

        /** Alberta: 49 to 60 N, east to -110, west to the Rockies border. The province-wide portal is asked only here (the country outline then drops the United States). */
        internal fun inAlberta(lat: Double, lng: Double): Boolean {
            if (lat !in 49.0..60.0 || lng > -110.0) return false
            if (lat >= WEST.last().first) return lng >= -120.0
            val i = WEST.indexOfLast { it.first <= lat }
            val a = WEST[i]
            val b = WEST[i + 1]
            return lng >= a.second + (b.second - a.second) * (lat - a.first) / (b.first - a.first)
        }
    }
}
