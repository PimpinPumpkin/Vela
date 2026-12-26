package app.vela.core.inspect

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * Every other department on the MyHealthDepartment platform whose site lists food places (the platform's own front page names them all; `mhd_net.tsv`, one line per site,
 * one line per site: path, authority, area, mode). InspectionMhd.kt reads the sites that publish a score or an outcome word in the search reply itself; most of these
 * publish neither, so the page of the newest inspection is read once more for its violations. Virginia, Tennessee, Hawaii, Montana, West Virginia, Ohio's counties and cities, and more.
 */
internal class MhdNetSite(val path: String, val authority: String, val area: UsArea, val mode: String, /** Measured by the shipping rule; a site that is not stays in the table and is not asked. */ val proven: Boolean) {
    /** The search reply's score is a 0 to 100 score of the department (Tennessee, Oregon). */
    val score get() = mode == "S"

    /** A site that names its food program otherwise ("Health" in Frisco). */
    val anyProgram get() = mode.endsWith("*")
}

internal class MhdNetSource(
    private val http: InspectionHttp,
    private val newest: () -> String = { java.time.LocalDate.now().plusDays(1).toString() },
    private val all: List<MhdNetSite> = SITES.filter { it.proven },
) : FoodInspectionSource {
    override val id = "us-mhd-net"
    override val openedOnly get() = true
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 18.8, -160.5, 79.0, -66.8) && all.any { it.area.has(lat, lng) }

    internal class Visit(val id: String, val date: String, val purpose: String, val score: String?)
    internal class Place(val premises: Premises, val visits: List<Visit>)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        for (site in all.filter { it.area.has(lat, lng, address) }) {
            for (term in terms(name, address)) {
                val reply = form.post(MhdSource.URL, body(site, term), "application/json") ?: continue
                val found = try {
                    places(site, Json.parseToJsonElement(reply))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw InspectionFetchException("bad json")
                }
                val p = matchAlone(name, address?.let(::plainOrdinals), lat, lng, found.map { it.premises }) ?: continue
                return recordOf(site, found.first { it.premises === p })
            }
        }
        return null
    }

    /**
     * The platform looks for the phrase inside names and addresses and returns 25 visits at most, so the street goes first, in the two ways departments write it ("2325 S Eads",
     * "2325 South Eads"; "1701 E 12" is in "1701 E 12th Street" and in "1701 E 12 ST"), then the name, then its longest word cut at an apostrophe.
     */
    internal fun terms(name: String, address: String?): List<String> {
        val street = street(address)?.let(::plainOrdinals)
        val word = InspectionMatcher.queryWords(name.replace('\'', ' ').replace('\u2019', ' ')).filter { it.length >= 3 }.maxByOrNull { it.length }
        return listOfNotNull(street, street?.let(::spelled), name.trim().takeIf { it.length >= 3 }, word).distinctBy { it.lowercase() }
    }

    private fun spelled(street: String): String = street.split(' ').joinToString(" ") { FULL[it] ?: it }

    internal fun body(site: MhdNetSite, term: String): String = buildJsonObject {
        put("task", "searchInspections")
        put("data", buildJsonObject { put("path", site.path); put("searchStr", term) })
    }.toString()

    internal fun places(site: MhdNetSite, root: JsonElement): List<Place> {
        val limit = newest()
        return ((root as? JsonArray) ?: return emptyList()).mapNotNull { it as? JsonObject }
            .filter { site.anyProgram || it.at("programName").prim()?.contains("food", ignoreCase = true) == true }
            .groupBy { it.at("permitID").prim() ?: "" }.filterKeys { it.isNotEmpty() }
            .mapNotNull { (key, rs) ->
                val visits = rs.mapNotNull { o ->
                    val d = dayOf(o.at("inspectionDate"))?.takeIf { it <= limit } ?: return@mapNotNull null
                    Visit(o.at("inspectionID").prim() ?: return@mapNotNull null, d, o.at("purpose").prim().orEmpty(), o.at("score").prim())
                }.sortedByDescending { it.date }
                val first = rs.first()
                val addr = listOf("addressLine1", "city", "zip").mapNotNull { first.at(it).prim() }.joinToString(" ").takeIf { it.isNotEmpty() }?.let(::plainOrdinals)
                val named = first.at("establishmentName").prim()
                if (visits.isEmpty() || named == null) null else Place(Premises(named, addr, Double.NaN, Double.NaN, key), visits)
            }
    }

    private suspend fun recordOf(site: MhdNetSite, p: Place): InspectionRecord? {
        val last = p.visits.first()
        val page = MhdSource.URL + site.path + "/inspection/?inspectionID=" + enc(last.id)
        if (site.score) {
            val entries = p.visits.mapNotNull { v ->
                val n = v.score?.toDoubleOrNull() ?: return@mapNotNull null
                InspectionEntry(v.date, "Inspection score ${if (n % 1.0 == 0.0) n.toLong().toString() else n.toString()} of 100", null, null)
            }
            return record(site.authority, entries, entries.firstOrNull()?.result ?: return null, null, page)?.copy(kind = "COUNT")
        }
        val html = try { http.get(page) } catch (e: CancellationException) { throw e } catch (e: InspectionFetchException) { null }
        val r = html?.let(::result) ?: Result("Inspected", null, null, emptyList())
        val label = if (last.purpose.isEmpty() || USUAL.containsMatchIn(last.purpose)) "" else last.purpose.trim() + ": "
        val detail = if (r.lines.isEmpty()) "" else ": " + r.lines.take(3).joinToString("; ") + (if (r.lines.size > 3) "; and ${r.lines.size - 3} more" else "")
        val entries = listOf(InspectionEntry(last.date, label + r.text + detail, r.status, r.count)) +
            p.visits.drop(1).map { v -> InspectionEntry(v.date, if (v.purpose.isEmpty()) "Inspected" else v.purpose.trim() + " inspection", null, null) }
        return InspectionRecord(site.authority, r.status, r.text, r.text, null, last.date, entries, page, kind = if (r.status == null) "COUNT" else "RESULT")
    }

    internal class Result(val text: String, val status: InspectionStatus?, val count: Int?, val lines: List<String>)

    /**
     * What the page of one inspection says: the placard where the department posts one (Hawaii), else the violations it lists. "No violations" only when the page shows the
     * filled-in checklist with nothing marked out: a page without a list and without a checklist holds a scanned report we do not read, so the row says "Inspected".
     */
    internal fun result(html: String): Result {
        val items = lines(html)
        val n = maxOf(items.size, times(html, "class=\"out-label"))
        PLACARD.find(html)?.groupValues?.get(1)?.lowercase()?.let { c -> COLORS[c]?.let { return Result(it.first, it.second, n, items) } }
        if (n > 0) return Result(countText(n, "violation"), null, n, items)
        return if (times(html, "class=\"in-label") >= 5) Result("No violations", null, 0, emptyList()) else Result("Inspected", null, null, emptyList())
    }

    /** The items of "Observations & Corrective Actions": each stands between empty lines and starts with the item number. */
    internal fun lines(html: String): List<String> {
        val head = html.indexOf("Corrective Actions</h")
        if (head < 0) return emptyList()
        val from = html.indexOf("observations-text\">", head)
        if (from < 0) return emptyList()
        val text = html.substring(from + 19, html.indexOf("</p>", from).takeIf { it > 0 } ?: return emptyList()).replace(SCRIPT, "")
        return text.split(GAP).map { htmlText(it) }.mapNotNull { b ->
            val m = ITEM.find(b) ?: return@mapNotNull null
            if (m.groupValues[1] == "999") return@mapNotNull null
            "(${m.groupValues[1]}) " + b.substring(m.range.last + 1).substringBefore("Corrective Actions:").trim().take(140)
        }
    }

    private fun times(text: String, what: String): Int {
        var n = 0
        var at = text.indexOf(what)
        while (at >= 0) { n++; at = text.indexOf(what, at + what.length) }
        return n
    }

    companion object {
        private val COMPASS = mapOf(
            "n" to "N", "s" to "S", "e" to "E", "w" to "W", "ne" to "NE", "nw" to "NW", "se" to "SE", "sw" to "SW", "north" to "N", "south" to "S", "east" to "E", "west" to "W",
            "northeast" to "NE", "northwest" to "NW", "southeast" to "SE", "southwest" to "SW",
        )
        private val FULL = mapOf("N" to "North", "S" to "South", "E" to "East", "W" to "West", "NE" to "Northeast", "NW" to "Northwest", "SE" to "Southeast", "SW" to "Southwest")
        private val COLORS = mapOf(
            "green" to ("Green placard" to InspectionStatus.PASS), "yellow" to ("Yellow placard" to InspectionStatus.CONDITIONAL), "red" to ("Red placard" to InspectionStatus.CLOSED),
        )
        private val USUAL = Regex("""^(?:routine|regular|standard|scheduled)\b""", RegexOption.IGNORE_CASE)
        private val PLACARD = Regex("""Placard Issued:\s*<strong[^>]*>\s*([A-Za-z]+)""")
        private val SCRIPT = Regex("""<script.*?</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        private val GAP = Regex("""(?:<br\s*/?>\s*){2,}""")
        private val ITEM = Regex("""^(?:Item\s*#?\s*)?(\d{1,3}[A-Za-z]?(?:-\d{1,2})?)\s*:""")

        /** "Suite 4, 2325 South Eads Street, Arlington" is "2325 S Eads": the number, its compass word, the first street word. */
        internal fun street(address: String?): String? {
            val part = InspectionMatcher.stripUnit(address ?: return null).split(',').firstOrNull { p -> p.trim().firstOrNull()?.isDigit() == true } ?: return null
            val w = part.trim().split(Regex("\\s+"))
            val out = mutableListOf(w[0])
            for (x in w.drop(1)) {
                val c = COMPASS[x.lowercase().trimEnd('.')]
                out.add(c ?: x.trimEnd('.'))
                if (c == null) break
            }
            return out.joinToString(" ").takeIf { out.size > 1 }
        }

        internal val SITES: List<MhdNetSite> by lazy {
            MhdNetSource::class.java.getResourceAsStream("/app/vela/core/inspect/mhd_net.tsv")?.bufferedReader(Charsets.UTF_8)?.useLines { lines ->
                lines.map { it.split('\t') }.filter { it.size >= 4 }.map { MhdNetSite(it[0], it[1], UsArea(it[2]), it[3], it.getOrNull(4) == "on") }.toList()
            } ?: emptyList()
        }
    }
}
