package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.model.distanceTo
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray

// ---- shared helpers

private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")

internal fun unescapeHtml(s: String): String = if ('&' !in s) s else ENTITY.replace(s) { m ->
    when (val e = m.groupValues[1]) {
        "amp" -> "&"
        "lt" -> "<"
        "gt" -> ">"
        "quot" -> "\""
        "apos" -> "'"
        "nbsp" -> " "
        else -> (if (e[1] == 'x') e.drop(2).toIntOrNull(16) else e.drop(1).toIntOrNull())?.let { String(Character.toChars(it)) } ?: m.value
    }
}

/** Visible text of an HTML page as trimmed non-empty tokens, one per element (script, style and comments dropped). Linear, no regex over the page. */
internal fun htmlTokens(html: String): List<String> {
    val out = ArrayList<String>()
    val cur = StringBuilder()
    fun flush() {
        if (cur.isNotBlank()) out.add(unescapeHtml(cur.toString()).trim())
        cur.setLength(0)
    }
    var i = 0
    while (i < html.length) {
        val c = html[i]
        if (c != '<') {
            cur.append(c)
            i++
            continue
        }
        when {
            html.startsWith("<!--", i) -> i = html.indexOf("-->", i).let { if (it < 0) html.length else it + 3 }
            html.startsWith("<script", i, true) -> { flush(); i = html.indexOf("</script>", i, true).let { if (it < 0) html.length else it + 9 } }
            html.startsWith("<style", i, true) -> { flush(); i = html.indexOf("</style>", i, true).let { if (it < 0) html.length else it + 8 } }
            else -> { flush(); i = html.indexOf('>', i).let { if (it < 0) html.length else it + 1 } }
        }
    }
    flush()
    return out
}

private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
private val DATE = Regex("^([A-Za-z]{3})[a-z]* (\\d{1,2}), (\\d{4})$")

/** "Nov 26, 2026" or "November 26, 2026" to 2026-11-26; null for anything else. */
internal fun usDate(s: String): String? {
    val m = DATE.matchEntire(s) ?: return null
    val mo = MONTHS.indexOf(m.groupValues[1].lowercase()) + 1
    if (mo == 0) return null
    return "%s-%02d-%02d".format(m.groupValues[3], mo, m.groupValues[2].toInt())
}

/** The official wording of Canadian provincial and municipal schemes onto the four levels; null for a word that is not a visit result (hazard ratings, convictions). */
internal fun canadianStatus(word: String): InspectionStatus? = when (word.trim().lowercase()) {
    "pass", "in compliance", "no infractions", "green", "compliant" -> InspectionStatus.PASS
    "conditional pass", "has infractions", "yellow", "non-critical violations" -> InspectionStatus.CONDITIONAL
    "not in compliance", "red", "non-compliant" -> InspectionStatus.FAIL
    "closed" -> InspectionStatus.CLOSED
    else -> null
}

// ---- Pass or Fail (passorfail.ca)

/** The site's search does not match a typographic apostrophe (a curly "Joe’s" finds nothing, a straight "Joe's" finds it). */
internal fun straightQuotes(s: String): String = s.replace('’', '\'').replace('‘', '\'').replace('ʼ', '\'')

internal class PofCity(val slug: String, val lat: Double, val lng: Double, val radiusKm: Int)

/** The cities the site covers that publish a visit result (hazard-rating and conviction-only cities are left out). */
internal object PofCities {
    val all = listOf(
        PofCity("airdrie", 51.292, -114.014, 8), PofCity("aurora", 44.006, -79.450, 8), PofCity("banff", 51.178, -115.571, 6),
        PofCity("brampton", 43.731, -79.762, 14), PofCity("burlington", 43.325, -79.799, 12), PofCity("caledon", 43.867, -79.867, 18),
        PofCity("calgary", 51.045, -114.057, 25), PofCity("cambridge", 43.361, -80.314, 12), PofCity("canmore", 51.089, -115.359, 7),
        PofCity("drumheller", 51.463, -112.709, 8), PofCity("east-gwillimbury", 44.100, -79.440, 12), PofCity("edmonton", 53.546, -113.494, 28),
        PofCity("georgina", 44.298, -79.439, 14), PofCity("grande-prairie", 55.170, -118.795, 10), PofCity("halton-hills", 43.629, -79.950, 14),
        PofCity("hamilton", 43.255, -79.871, 22), PofCity("jasper", 52.873, -118.082, 6), PofCity("kamloops", 50.674, -120.327, 14),
        PofCity("kelowna", 49.888, -119.496, 18), PofCity("king", 44.000, -79.600, 15), PofCity("kitchener", 43.452, -80.492, 12),
        PofCity("lethbridge", 49.694, -112.833, 12), PofCity("london", 42.984, -81.246, 18), PofCity("markham", 43.856, -79.337, 14),
        PofCity("medicine-hat", 50.040, -110.677, 10), PofCity("milton", 43.518, -79.877, 12), PofCity("mississauga", 43.589, -79.644, 16),
        PofCity("moose-jaw", 50.393, -105.535, 8), PofCity("newmarket", 44.059, -79.461, 8), PofCity("north-vancouver-city", 49.320, -123.073, 6),
        PofCity("north-vancouver-district", 49.350, -123.020, 10), PofCity("oakville", 43.468, -79.687, 12), PofCity("osoyoos", 49.032, -119.468, 6),
        PofCity("ottawa", 45.4215, -75.6972, 35), PofCity("penticton", 49.499, -119.594, 10), PofCity("prince-albert", 53.203, -105.753, 8),
        PofCity("red-deer", 52.268, -113.811, 10), PofCity("regina", 50.445, -104.619, 14), PofCity("revelstoke", 51.000, -118.196, 8),
        PofCity("richmond", 49.166, -123.134, 10), PofCity("richmond-hill", 43.883, -79.440, 10), PofCity("saskatoon", 52.133, -106.670, 16),
        PofCity("st-albert", 53.630, -113.626, 8), PofCity("sun-peaks", 50.883, -119.886, 5), PofCity("sylvan-lake", 52.309, -114.097, 6),
        PofCity("toronto", 43.6532, -79.3832, 25), PofCity("vancouver", 49.2827, -123.1207, 14), PofCity("vaughan", 43.836, -79.498, 12),
        PofCity("vernon", 50.267, -119.272, 12), PofCity("waterloo", 43.466, -80.520, 10), PofCity("west-vancouver", 49.328, -123.160, 10),
        PofCity("whistler", 50.116, -122.957, 10), PofCity("whitchurch-stouffville", 43.970, -79.245, 10),
    )

    /** Cities whose radius holds the point, nearest first (by distance over radius), at most two. */
    fun near(lat: Double, lng: Double): List<PofCity> {
        val at = LatLng(lat, lng)
        return all.map { it to at.distanceTo(LatLng(it.lat, it.lng)) / (it.radiusKm * 1000.0) }
            .filter { it.second <= 1.0 }.sortedBy { it.second }.take(2).map { it.first }
    }
}

/**
 * Pass or Fail (passorfail.ca), the Canadian aggregator: a name search inside the city, then the premises page, which carries the
 * authority's own result words, the authority's name and the visit history. No key, no session. The site's own derived colors
 * are never read; only the published result words are mapped.
 */
class PassOrFailSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "passorfail"
    override fun covers(lat: Double, lng: Double, country: String?) = PofCities.near(lat, lng).isNotEmpty()

    internal class Card(val path: String, val name: String, val address: String?)
    internal class Detail(val record: InspectionRecord, val lat: Double, val lng: Double)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        var failure: InspectionFetchException? = null
        for (city in PofCities.near(lat, lng)) {
            try {
                var cards = emptyList<Card>()
                fun mine(list: List<Card>) = list.filter { InspectionMatcher.sameBusiness(name, it.name) }.sortedByDescending { InspectionMatcher.nameSimilarity(name, it.name) }
                for (q in searchTexts(name)) {
                    val html = http.get("$BASE/search?q=${enc(q)}&city=${city.slug}") ?: continue
                    val found = parseCards(html)
                    cards = mine(found)
                    // thirty rows a page: a chain's branch further down is found by its house number ("Subway 11763" gives one row, live 2026-12-25)
                    val number = InspectionMatcher.addressKey(address)?.first
                    if (found.size >= PAGE_ROWS && number != null && cards.none { InspectionMatcher.sameAddress(address, it.address) }) {
                        cards = mine(parseCards(http.get("$BASE/search?q=${enc("$q $number")}&city=${city.slug}").orEmpty())) + cards
                    }
                    if (cards.isNotEmpty()) break // other places only: the shorter text is tried once more
                }
                val byAddress = cards.filter { InspectionMatcher.sameAddress(address, it.address) }
                val tries = if (byAddress.isNotEmpty()) byAddress.take(1) else cards.take(2)
                for (c in tries) {
                    val d = parseDetail(http.get(BASE + c.path) ?: continue, BASE + c.path) ?: continue
                    val ok = byAddress.isNotEmpty() ||
                        InspectionMatcher.match(name, address, LatLng(lat, lng), listOf(Premises(c.name, c.address, d.lat, d.lng, c.path))) != null
                    if (ok) {
                        InspectionMatcher.noteMatch(name, c.name, c.address, if (byAddress.isNotEmpty()) "address" else "position")
                        return d.record
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: InspectionFetchException) {
                failure = e
            }
        }
        failure?.let { throw it }
        return null
    }

    /** The site matches every typed word against the name and address, so a branch suffix ("Name - Street") finds nothing: the name before it, then its first two words. */
    internal fun searchTexts(name: String): List<String> {
        val base = straightQuotes(name).substringBefore(" - ").substringBefore(" – ").substringBefore(" | ").substringBefore("(").trim()
        val two = InspectionMatcher.queryWords(base).take(2).joinToString(" ")
        return listOf(base, two).filter { it.isNotBlank() }.distinct()
    }

    internal fun parseCards(html: String): List<Card> {
        val out = ArrayList<Card>()
        var from = 0
        while (out.size < 120) {
            val a = html.indexOf("<a ", from)
            if (a < 0) break
            val end = html.indexOf("</a>", a)
            if (end < 0) break
            from = end + 4
            val chunk = html.substring(a, end)
            val h = chunk.indexOf("href=\"")
            if (h < 0) continue
            val close = chunk.indexOf('"', h + 6)
            if (close < 0) continue
            val path = chunk.substring(h + 6, close)
            if (!path.startsWith("/") || "/restaurants/" !in path) continue
            val t = htmlTokens(chunk)
            val name = t.getOrNull(0) ?: continue
            out.add(Card(path, name, t.getOrNull(1)?.substringBefore(" · ")?.takeIf { it.isNotBlank() }))
        }
        return out
    }

    internal fun parseDetail(html: String, url: String): Detail? {
        val t = htmlTokens(html)
        val s = t.indexOf("Current status")
        if (s < 0) return null
        val statusWord = t.getOrNull(s + 1) ?: return null
        val authority = t.firstOrNull { it.startsWith("Source: ") }?.removePrefix("Source: ")?.removePrefix("the ")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val entries = ArrayList<InspectionEntry>()
        var i = t.indexOfFirst { it.startsWith("This restaurant has been inspected") }.coerceAtLeast(0)
        while (i < t.size) {
            val date = if (t[i].length <= 12) usDate(t[i]) else null
            val word = if (date != null) t.getOrNull(i + 1) else null
            val status = word?.let { canadianStatus(it) }
            if (date != null && word != null && status != null) {
                val n = t.getOrNull(i + 2)?.let { c -> if (c.equals("No violations", true)) 0 else VIOLATIONS.matchEntire(c)?.groupValues?.get(1)?.toIntOrNull() }
                entries.add(InspectionEntry(date, word, status, n))
                i += 2
            } else {
                i++
            }
        }
        if (entries.isEmpty()) {
            val st = canadianStatus(statusWord) ?: return null
            val li = t.indexOf("Latest inspection")
            if (li < 0) return null
            val date = t.getOrNull(li + 1)?.let(::usDate) ?: return null
            val n = t.drop(li + 2).take(3).firstNotNullOfOrNull { c -> if (c.equals("No Violations Found", true)) 0 else FOUND.matchEntire(c)?.groupValues?.get(1)?.toIntOrNull() }
            entries.add(InspectionEntry(date, statusWord, st, n))
        }
        val rec = record(authority, entries, statusWord, null, url)?.copy(via = "Pass or Fail") ?: return null
        val (la, ln) = coordinates(html)
        return Detail(rec, la, ln)
    }

    /** The premises' position from the page's map props (`"lat":49.27,"lng":-123.09`, escaped inside the page's data script); NaN when absent. */
    private fun coordinates(html: String): Pair<Double, Double> {
        var i = html.indexOf("lat\\\":")
        if (i < 0) i = html.indexOf("\"lat\":")
        if (i < 0) return Double.NaN to Double.NaN
        val m = COORD.find(html.substring(maxOf(0, i - 1), minOf(html.length, i + 80))) ?: return Double.NaN to Double.NaN
        return m.groupValues[1].toDouble() to m.groupValues[2].toDouble()
    }

    companion object {
        const val BASE = "https://passorfail.ca"
        const val PAGE_ROWS = 30
        private val VIOLATIONS = Regex("^(\\d+) violations?$", RegexOption.IGNORE_CASE)
        private val FOUND = Regex("^(\\d+) violations? found$", RegexOption.IGNORE_CASE)
        private val COORD = Regex("lat\\\\?\":(-?\\d+\\.\\d+),\\\\?\"lng\\\\?\":(-?\\d+\\.\\d+)")
    }
}

// ---- OpenWarning (openwarning.com)

/** OpenWarning's JSON listing: ten provinces and territories, latest result only, a snapshot that can be months old (the row shows its date). */
class OpenWarningSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "openwarning"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 41.6, -141.1, 84.0, -52.5)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val prov = provinceOf(address) ?: return null
        val words = InspectionMatcher.queryWords(name).filter { it.length >= 3 }.take(3).joinToString(" ")
        if (words.isEmpty()) return null
        val number = InspectionMatcher.addressKey(address)?.first
        val queries = listOfNotNull(number?.let { "$words $it" }, words)
        for (q in queries) {
            val body = http.get("$BASE/api/facilities?q=${enc(q)}&province=$prov&limit=100&sort=latest") ?: continue
            val root = try {
                Json.parseToJsonElement(body)
            } catch (e: Exception) {
                throw InspectionFetchException("bad json")
            }
            val list = parse(root)
            val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list.map { it.first })
            if (p != null) return list.first { it.first === p }.second
        }
        return null
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> =
        (root as? JsonObject)?.get("facilities")?.jsonArray?.mapNotNull { it as? JsonObject }?.mapNotNull { o ->
            val name = o.str("name") ?: return@mapNotNull null
            val raw = o.str("latest_result") ?: return@mapNotNull null
            val status = canadianStatus(raw) ?: return@mapNotNull null
            val date = day(o.str("latest_date")) ?: return@mapNotNull null
            val region = o.str("source_region")
            val authority = when {
                region == null -> "Provincial health inspection"
                "health" in region.lowercase() -> region
                else -> "$region public inspection data"
            }
            val addr = listOfNotNull(o.str("address"), o.str("city")).joinToString(", ")
            val key = o.str("external_id") ?: o.str("id") ?: name
            val entry = InspectionEntry(date, raw, status, o.str("latest_issues")?.toIntOrNull())
            val rec = record(authority, listOf(entry), raw, null, BASE)?.copy(via = "OpenWarning") ?: return@mapNotNull null
            Premises(name, addr, o.num("latitude"), o.num("longitude"), key) to rec
        } ?: emptyList()

    companion object {
        const val BASE = "https://openwarning.com"
        private val CODE = Regex("\\b(AB|BC|MB|NB|NL|NS|NT|NU|ON|PE|QC|SK|YT)\\b")
        private val POSTAL = Regex("\\b([ABCEGHJKLMNPRSTVXY])\\d[A-Z][ -]?\\d[A-Z]\\d\\b")
        private val BY_LETTER = mapOf(
            'A' to "NL", 'B' to "NS", 'C' to "PE", 'E' to "NB", 'G' to "QC", 'H' to "QC", 'J' to "QC", 'K' to "ON", 'L' to "ON", 'M' to "ON",
            'N' to "ON", 'P' to "ON", 'R' to "MB", 'S' to "SK", 'T' to "AB", 'V' to "BC", 'X' to "NT", 'Y' to "YT",
        )

        /** The province a Canadian address names (postal code first, then a two-letter code); null for any other address, so no request is made. */
        internal fun provinceOf(address: String?): String? {
            if (address.isNullOrBlank()) return null
            POSTAL.find(address)?.let { return BY_LETTER[it.groupValues[1][0]] }
            return CODE.find(address)?.groupValues?.get(1)
        }
    }
}

// ---- Oivakartta (oivakartta.fi): Finland, free, the Finnish Food Authority's Oiva results

/**
 * oivakartta.fi, the free Finland-only map: one position query returns the OpenStreetMap places around a point with their Oiva
 * result (the server has already matched them; only a `confident` match is used). The result keeps its Finnish word with the
 * English one beside it, and the official report is the link.
 */
class OivakarttaSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "oivakartta"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 59.7, 19.0, 70.2, 31.7)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val body = http.get("$BASE/api/places?lat=${"%.6f".format(java.util.Locale.ROOT, lat)}&lon=${"%.6f".format(java.util.Locale.ROOT, lng)}&radius=120") ?: return null
        val root = try {
            Json.parseToJsonElement(body)
        } catch (e: Exception) {
            throw InspectionFetchException("bad json")
        }
        val list = parse(root)
        val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list.map { it.first }) ?: return null
        return list.first { it.first === p }.second
    }

    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> =
        (root as? JsonObject)?.get("places")?.jsonArray?.mapNotNull { it as? JsonObject }?.mapNotNull { o ->
            val oiva = o["oiva"] as? JsonObject ?: return@mapNotNull null
            if ((oiva["confident"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull != "true") return@mapNotNull null
            val last = grade(oiva.str("grade") ?: return@mapNotNull null, day(oiva.str("inspectionDate")) ?: return@mapNotNull null) ?: return@mapNotNull null
            val earlier = (oiva["historia"] as? kotlinx.serialization.json.JsonArray)?.mapNotNull { it as? JsonObject }?.mapNotNull { h ->
                grade(h.str("grade") ?: return@mapNotNull null, day(h.str("inspectionDate")) ?: return@mapNotNull null)
            } ?: emptyList()
            val rec = record("Finnish Food Authority", listOf(last) + earlier, last.result, null, oiva.str("reportUrl"))?.copy(via = "Oivakartta") ?: return@mapNotNull null
            Premises(o.str("name") ?: return@mapNotNull null, o.str("address"), o.num("lat"), o.num("lon"), o.str("id") ?: "") to rec
        } ?: emptyList()

    private fun grade(key: String, date: String): InspectionEntry? = when (key) {
        "oivallinen" -> InspectionEntry(date, "Excellent", InspectionStatus.PASS, null)
        "hyva" -> InspectionEntry(date, "Good", InspectionStatus.PASS, null)
        "korjattavaa" -> InspectionEntry(date, "Needs fixing", InspectionStatus.CONDITIONAL, null)
        "huono" -> InspectionEntry(date, "Poor", InspectionStatus.FAIL, null)
        else -> null
    }

    companion object { const val BASE = "https://oivakartta.fi" }
}
