package app.vela.core.inspect

import app.vela.core.model.LatLng
import app.vela.core.util.scan
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.InputStream
import java.util.Locale
import java.util.zip.GZIPInputStream

/*
 * Official sources that need more than a query URL: a POST search (Tennessee, India), an HTML search page read by pattern (Czech Republic),
 * and a bundled national list matched in its own script (South Korea). Same light-client rules as the generic readers: one lookup per
 * sheet open (a second request only after a match), capped bodies (InspectionHttp), 6 s timeout, 6 h backoff on 403 or 429. The place
 * sheet caches the answer; nothing here runs under Low data or offline (the repository gates that).
 */

private val ENTITY = Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z]+);")

/** The text of an HTML fragment: tags dropped, entities decoded, white space collapsed. */
internal fun htmlText(s: String): String =
    ENTITY.replace(s.replace(Regex("<[^>]*>"), " ")) { m ->
        val e = m.groupValues[1]
        when {
            e.startsWith("#x") -> e.drop(2).toIntOrNull(16)?.let { String(Character.toChars(it)) } ?: m.value
            e.startsWith("#") -> e.drop(1).toIntOrNull()?.let { String(Character.toChars(it)) } ?: m.value
            else -> when (e) { "amp" -> "&"; "lt" -> "<"; "gt" -> ">"; "quot" -> "\""; "apos" -> "'"; "nbsp" -> " "; else -> m.value }
        }
    }.replace(Regex("\\s+"), " ").trim()

/** The value of an attribute of one tag, in double or single quotes and in any order: Alberta's page changed from one to the other. */
internal fun htmlAttr(tag: String, name: String): String? =
    Regex("""(?<![\w-])""" + Regex.escape(name) + """\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE).find(tag)?.let { m -> m.groups[1]?.value ?: m.groups[2]?.value }

private fun longestWord(name: String): String? =
    InspectionMatcher.queryWords(name).filter { it.length >= 3 }.maxByOrNull { it.length }

private fun pick(list: List<Pair<Premises, InspectionRecord>>, name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
    val p = InspectionMatcher.match(name, address, LatLng(lat, lng), list.map { it.first }) ?: return null
    return list.first { it.first === p }.second
}

private fun <T> parsed(body: String, f: (JsonElement) -> T): T = try {
    f(Json.parseToJsonElement(body))
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    throw InspectionFetchException("bad json")
}

/** Tennessee Department of Health: a keyless POST search of the state's inspection site (MyHealthDepartment), scores 0 to 100. */
internal class TennesseeSource(
    private val http: InspectionHttp,
    private val newest: () -> String = { java.time.LocalDate.now().plusDays(1).toString() },
) : FoodInspectionSource {
    override val id = "us-tn-doh"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 34.98, -90.31, 36.68, -81.64)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        // The site matches a phrase inside names and addresses, 25 rows at most: the full name first, then its longest word when that finds nothing.
        for (term in listOfNotNull(name.trim().takeIf { it.length >= 3 }, longestWord(name)).distinct()) {
            val body = form.post(URL, searchBody(term), "application/json") ?: continue
            pick(parsed(body) { parse(it) }, name, address, lat, lng)?.let { return it }
        }
        return null
    }

    internal fun searchBody(term: String): String =
        buildJsonObject {
            put("task", "searchInspections")
            put("data", buildJsonObject { put("path", "tennessee"); put("searchStr", term) })
        }.toString()

    /**
     * One premises per permit; pools and the site's other programs are left out. 90 and over passes, 70 to 89 is conditional, under 70 fails
     * (70 is the passing score of the state's food service rules; the bands are Vela's, the site publishes only the number).
     */
    internal fun parse(root: JsonElement): List<Pair<Premises, InspectionRecord>> {
        val limit = newest()
        return ((root as? JsonArray) ?: return emptyList()).mapNotNull { it as? JsonObject }
            .filter { it.at("programName").prim()?.startsWith("Food") == true }
            .groupBy { it.at("permitID").prim() ?: "" }.filterKeys { it.isNotEmpty() }
            .mapNotNull { (key, rs) ->
                val entries = rs.mapNotNull { o ->
                    val d = dayOf(o.at("inspectionDate")) ?: return@mapNotNull null
                    if (d > limit) return@mapNotNull null
                    val n = o.at("score").prim()?.toDoubleOrNull() ?: return@mapNotNull null
                    val st = if (n >= 90) InspectionStatus.PASS else if (n >= 70) InspectionStatus.CONDITIONAL else InspectionStatus.FAIL
                    InspectionEntry(d, "Score ${n.toInt()}", st, null)
                }
                val last = entries.maxByOrNull { it.date } ?: return@mapNotNull null
                val first = rs.first()
                val addr = listOf("addressLine1", "city", "zip").mapNotNull { first.at(it).prim() }.joinToString(" ").takeIf { it.isNotEmpty() }
                val rec = record("Tennessee Department of Health", entries, last.result, last.result.removePrefix("Score "), "https://inspections.myhealthdepartment.com/tennessee") ?: return@mapNotNull null
                Premises(first.at("establishmentName").prim() ?: return@mapNotNull null, addr, Double.NaN, Double.NaN, key) to rec
            }
    }

    companion object { const val URL = "https://inspections.myhealthdepartment.com/" }
}

/** India, FSSAI Hygiene Rating register: a POST form search by eatery name and state; only premises that earned a rating are listed (a certified list). */
internal class FssaiSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "in-fssai-hygiene"
    /** The rectangle holds Dhaka, Kathmandu, Colombo and Lahore too: a place inside another country's outline is not asked for here. */
    override fun covers(lat: Double, lng: Double, country: String?) =
        bbox(lat, lng, 6.5, 68.0, 35.7, 97.5) && app.vela.core.safety.SafetyCountryOutlines.isoAt(lat, lng).let { it == null || it == "IN" }

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val form = http as? InspectionForm ?: return null
        val word = longestWord(name) ?: return null
        for (state in nearestStates(lat, lng)) {
            val body = form.post(URL, formBody(word, state), "application/x-www-form-urlencoded") ?: continue
            pick(parse(body), name, address, lat, lng)?.let { return it }
        }
        return null
    }

    internal fun formBody(word: String, state: String) = "eateryName=${enc(word)}&state=$state&district=&submit=search"

    /** The two states whose capitals are nearest, since a border town may sit in either. */
    internal fun nearestStates(lat: Double, lng: Double): List<String> =
        CAPITALS.sortedBy { (_, la, lo) -> (la - lat) * (la - lat) + (lo - lng) * (lo - lng) * 0.8 }.take(2).map { it.first }

    internal fun parse(html: String): List<Pair<Premises, InspectionRecord>> =
        Regex("<tr>\\s*<td>\\d+</td>(.*?)</tr>", RegexOption.DOT_MATCHES_ALL).scan(html).mapNotNull { m ->
            val cells = Regex("<td[^>]*>(.*?)</td>", RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1]).map { it.groupValues[1] }.toList()
            if (cells.size < 4) return@mapNotNull null
            val name = htmlText(cells[0]).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val rating = Regex("title=\"([^\"]+)\"").find(cells[3])?.groupValues?.get(1) ?: htmlText(cells[3])
            val start = Regex("(\\d{2})-(\\d{2})-(\\d{4})").find(cells.getOrNull(4) ?: "")?.let { "${it.groupValues[3]}-${it.groupValues[2]}-${it.groupValues[1]}" } ?: return@mapNotNull null
            val title = "Hygiene rating: $rating"
            val rec = record("Food Safety and Standards Authority of India (FSSAI), Hygiene Rating", listOf(InspectionEntry(start, title, InspectionStatus.PASS, null)), title, rating, URL)
                ?.copy(kind = "CERTIFIED") ?: return@mapNotNull null
            Premises(name, htmlText(cells[2]).takeIf { it.isNotEmpty() }, Double.NaN, Double.NaN, htmlText(cells[1])) to rec
        }.toList()

    companion object {
        const val URL = "https://hygiene.fssai.gov.in/knowRating.php"

        /** State code of the form, capital latitude and longitude. */
        val CAPITALS = listOf(
            Triple("AN", 11.62, 92.73), Triple("AP", 16.51, 80.52), Triple("AR", 27.10, 93.62), Triple("AS", 26.14, 91.74), Triple("BI", 25.61, 85.14),
            Triple("CH", 30.74, 76.79), Triple("CG", 21.25, 81.63), Triple("DN", 20.27, 73.02), Triple("DD", 20.41, 72.83), Triple("DL", 28.61, 77.21),
            Triple("GO", 15.50, 73.83), Triple("GJ", 23.22, 72.65), Triple("HA", 30.73, 76.78), Triple("HI", 31.10, 77.17), Triple("JK", 34.08, 74.80),
            Triple("JH", 23.34, 85.31), Triple("KA", 12.97, 77.59), Triple("KE", 8.52, 76.94), Triple("LD", 34.15, 77.58), Triple("LK", 10.57, 72.64),
            Triple("MP", 23.26, 77.41), Triple("MH", 19.08, 72.88), Triple("MA", 24.82, 93.94), Triple("ME", 25.57, 91.88), Triple("MI", 23.73, 92.72),
            Triple("NG", 25.67, 94.11), Triple("OR", 20.30, 85.82), Triple("PY", 11.93, 79.83), Triple("PJ", 30.90, 75.86), Triple("RJ", 26.91, 75.79),
            Triple("SI", 27.33, 88.61), Triple("TN", 13.08, 80.27), Triple("TE", 17.38, 78.48), Triple("TR", 23.83, 91.28), Triple("UP", 26.85, 80.95),
            Triple("UT", 30.32, 78.03), Triple("WB", 22.57, 88.36),
        )
    }
}

/**
 * Czech Republic, SZPI "Potraviny na pranyri" list of closed premises (CLOSED_BY_ORDER): a text search of the register's own search page,
 * then the detail page of the matched premises for the dates. The register lists the legal name and, as a title, the trade name; both are
 * offered to the matcher.
 */
internal class CzechClosuresSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "cz-szpi-closures"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 48.55, 12.09, 51.06, 18.87)

    class Tile(val id: String, val legal: String, val trade: String?, val address: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val term = searchTerm(name, address) ?: return null
        val html = http.get(SEARCH + enc(term)) ?: return null
        val tiles = tiles(html)
        val cands = tiles.flatMap { t ->
            listOfNotNull(t.legal, t.trade).distinct().map { Premises(it, streetFirst(t.address)?.let { s -> s + " " + t.address.substringAfter(',', "") }, Double.NaN, Double.NaN, t.id) }
        }
        val p = InspectionMatcher.match(name, streetFirst(address), LatLng(lat, lng), cands) ?: return null
        val detail = http.get(DETAIL + p.key + TAIL) ?: return null
        return record(detail, tiles.first { it.id == p.key })
    }

    /** The street and house number of the place when it has them (the register searches names and addresses alike), else its longest name word. */
    internal fun searchTerm(name: String, address: String?): String? {
        val head = address?.substringBefore(',')?.trim()
        if (head != null && head.any { it.isDigit() } && head.any { it.isLetter() }) return head
        return longestWord(name)
    }

    internal fun tiles(html: String): List<Tile> =
        html.split("<div class='workshop f-item'>").drop(1).mapNotNull { seg ->
            val id = Regex("WDetail\\.aspx\\?id=(\\d+)").find(seg)?.groupValues?.get(1) ?: return@mapNotNull null
            val link = Regex("<a id=\"[^\"]*lbWsListSelect[^\"]*\"([^>]*)>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).find(seg) ?: return@mapNotNull null
            val trade = Regex("title=\"([^\"]*)\"").find(link.groupValues[1])?.groupValues?.get(1)?.let { htmlText(it) }?.takeIf { it.isNotEmpty() }
            val addr = Regex("lblWsListAddress[^>]*>(.*?)</span>", RegexOption.DOT_MATCHES_ALL).find(seg)?.groupValues?.get(1)?.let { htmlText(it) } ?: ""
            Tile(id, htmlText(link.groupValues[2]), trade, addr)
        }

    private fun czDay(s: String?): String? =
        s?.let { Regex("(\\d{1,2})\\.(\\d{1,2})\\.(\\d{4})").find(it) }?.let { "%s-%02d-%02d".format(Locale.ROOT, it.groupValues[3], it.groupValues[2].toInt(), it.groupValues[1].toInt()) }

    internal fun record(detail: String, tile: Tile): InspectionRecord? {
        fun span(idPart: String) = Regex("id=\"[^\"]*$idPart\"[^>]*>(.*?)</", RegexOption.DOT_MATCHES_ALL).find(detail)?.groupValues?.get(1)?.let { htmlText(it) }
        val closed = czDay(span("lblWsDetailCloseDate")) ?: return null
        val reopened = czDay(span("lblWsDetailReopenDate"))
        val state = Regex("id=\"[^\"]*lnkWsDetailCloseState\"[^>]*>(.*?)</a>", RegexOption.DOT_MATCHES_ALL).find(detail)?.groupValues?.get(1)?.let { htmlText(it) }
        val stillClosed = reopened == null && state?.contains("Znovu") != true
        val text = if (stillClosed) "Closed by order on $closed" else "Closed by order on $closed, reopened ${reopened ?: ""}".trim().trimEnd(',')
        val status = if (stillClosed) InspectionStatus.CLOSED else InspectionStatus.FAIL
        return InspectionRecord(
            "Czech Agricultural and Food Inspection Authority (Statni zemedelska a potravinarska inspekce)", status, text, text, null, closed,
            listOf(InspectionEntry(closed, text, status, null)), DETAIL + tile.id + TAIL, null, "CLOSED_BY_ORDER",
        )
    }

    companion object {
        const val SEARCH = "https://www.potravinynapranyri.cz/WSearch.aspx?lang=cs&design=default&archive=actual&listtype=tiles&submitsearch=1&stext="
        const val DETAIL = "https://www.potravinynapranyri.cz/WDetail.aspx?id="
        const val TAIL = "&lang=cs&design=default&archive=actual&listtype=tiles"
    }
}

/**
 * South Korea, Ministry of Food and Drug Safety restaurant hygiene grade designations (Excellent, Good, Fair; a CERTIFIED list): a bundled
 * index of the published designation list, matched in Hangul. The road address (road name plus building number) is the key; the native name
 * then has to share Hangul syllable pairs with the listed name, or a Latin word of it. Needs the place's address in Korean.
 */
internal class KoreaHygieneSource(
    private val open: () -> InputStream? = { KoreaHygieneSource::class.java.getResourceAsStream(RESOURCE) },
) : FoodInspectionSource {
    override val id = "kr-mfds-hygiene"
    /** South Korea's own land: the peninsula and Jeju, then Ulleung; the box west of 128.9 E and the one north of 34.85 N leave out Tsushima and Fukuoka. */
    override fun covers(lat: Double, lng: Double, country: String?) =
        bbox(lat, lng, 33.0, 124.5, 38.7, 128.9) || bbox(lat, lng, 34.85, 128.9, 38.7, 129.7) || bbox(lat, lng, 37.4, 130.7, 37.6, 131.0)

    internal class Row(val name: String, val address: String, val grade: String, val date: String)

    private val byRoad: Map<String, List<Row>> by lazy {
        val m = HashMap<String, MutableList<Row>>()
        try {
            open()?.use { raw ->
                GZIPInputStream(raw).bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    val f = line.split('\t')
                    if (f.size >= 4) roadKey(f[1])?.let { k -> m.getOrPut(k) { ArrayList(2) }.add(Row(f[0], f[1], f[2], f[3])) }
                }
            }
        } catch (e: java.io.IOException) {
            m.clear()
        }
        m
    }

    /** The same rows keyed by building number, for an address in English (built on the first one). */
    private val byNumber: Map<String, List<Pair<String, Row>>> by lazy {
        val m = HashMap<String, MutableList<Pair<String, Row>>>()
        for ((k, rows) in byRoad) for (r in rows) m.getOrPut(k.substringAfterLast(' ')) { ArrayList(4) }.add(k to r)
        m
    }

    /** The listed rows at this address, each with whether the road name was confirmed (always for an address in Hangul). */
    internal fun rowsAt(address: String): List<Pair<Row, Boolean>> {
        val hangulKey = if (address.any { it in '가'..'힣' }) roadKey(address) else null
        if (hangulKey != null) {
            val key = hangulKey
            val gu = KoreaMatch.districtOf(address)
            return byRoad[key].orEmpty().filter { gu == null || KoreaMatch.districtOf(it.address).let { g -> g == null || g == gu } }.map { it to true }
        }
        val en = KoreaMatch.parseEnglish(address) ?: return emptyList()
        val gu = en.district ?: return emptyList()
        return byNumber[en.number].orEmpty().mapNotNull { (key, r) ->
            val g = KoreaMatch.districtOf(r.address) ?: return@mapNotNull null
            if (!KoreaMatch.sameDistrict(KoreaMatch.romanize(g.dropLast(1)), gu)) return@mapNotNull null
            if (en.city != null && !KoreaMatch.inCity(r.address, en.city)) return@mapNotNull null
            r to (KoreaMatch.sameRoad(KoreaMatch.roadOf(key), en.road) || KoreaMatch.roadWordOf(key)?.let { KoreaMatch.sameRoad(it, en.road) } == true)
        }
    }

    /** Sp-foodkorea-1202: the business name (Hangul) and the district and building number must agree; with the road name too the brand alone is enough. A name alone never matches. */
    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        val best = rowsAt(address ?: return null)
            .filter { (r, roadOk) -> KoreaMatch.sameName(name, r.name) || (roadOk && (KoreaMatch.sameBrand(name, r.name) || KoreaMatch.sameNameSpelled(name, r.name))) }
            .map { it.first }.maxByOrNull { it.date } ?: return null
        InspectionMatcher.noteMatch(name, best.name, best.address)
        return toRecord(best)
    }

    internal fun toRecord(r: Row): InspectionRecord? {
        val word = GRADES[r.grade] ?: return null
        val text = "Hygiene grade: $word"
        return InspectionRecord(
            "Ministry of Food and Drug Safety, restaurant hygiene grade", InspectionStatus.PASS, text, text, word, r.date,
            listOf(InspectionEntry(r.date, text, InspectionStatus.PASS, null)), "https://www.foodsafetykorea.go.kr/", null, "CERTIFIED",
        )
    }

    internal fun size() = byRoad.values.sumOf { it.size }

    companion object {
        const val RESOURCE = "/app/vela/core/inspect/bulk_kr.tsv.gz"
        private val GRADES = mapOf("1" to "Excellent", "2" to "Good", "3" to "Fair")
        private val ROAD = Regex("([가-힣A-Za-z0-9]+(?:로|길))(?:\\s?(\\d+번길))?\\s*(\\d+(?:-\\d+)?)")

        /** "판교역로146번길 20" from an address with or without the spaces: road name (with its branch road) and building number. */
        fun roadKey(address: String): String? {
            val m = ROAD.find(address) ?: return null
            return m.groupValues[1] + m.groupValues[2] + " " + m.groupValues[3]
        }

        private fun norm(s: String) = s.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }

        private fun pairs(s: String): List<String> {
            val h = s.filter { it in '가'..'힣' }
            return if (h.length < 2) emptyList() else (0 until h.length - 1).map { h.substring(it, it + 2) }
        }

        /** Dice overlap of Hangul syllable pairs; a shared Latin word of 3 or more letters counts as a full match. */
        fun nameScore(a: String, b: String): Double {
            val x = norm(a)
            val y = norm(b)
            if (x.isEmpty() || y.isEmpty()) return 0.0
            if (x == y) return 1.0
            val latin = Regex("[a-z][a-z0-9]{2,}")
            val ly = latin.findAll(y).map { it.value }.toSet()
            if (latin.findAll(x).any { it.value in ly }) return 1.0
            val px = pairs(x)
            val py = pairs(y)
            if (px.isEmpty() || py.isEmpty()) return 0.0
            val left = py.toMutableList()
            var hit = 0
            for (p in px) if (left.remove(p)) hit++
            return 2.0 * hit / (px.size + py.size)
        }
    }
}

/**
 * Reykjavik, Heilbrigdiseftirlit Reykjavikur (Public Health Authority), "Nidurstodur heilbrigdiseftirlits": every licensed premises with the rating of its
 * last visit, 5 (requirements met) down to 0 (operation stopped). A GET search of her.reykjavik.is by name; the page is server-rendered cards. Street names
 * are declined differently in the register and on a map ("Myrargotu" and "Myrargata"), so an address matches on house number plus the first five letters.
 */
internal class ReykjavikHerSource(private val http: InspectionHttp) : FoodInspectionSource {
    override val id = "is-her-reykjavik"
    override fun covers(lat: Double, lng: Double, country: String?) = bbox(lat, lng, 63.95, -22.10, 64.25, -21.55)

    class Card(val name: String, val address: String, val rating: Int, val date: String)

    override suspend fun lookup(name: String, address: String?, lat: Double, lng: Double): InspectionRecord? {
        // The longest words that are not the city's name; the second only when the first finds no same-named premises.
        val words = InspectionMatcher.queryWords(name).filter { it.length >= 3 && it != "reykjavik" && it != "iceland" }.sortedByDescending { it.length }.take(2)
        val want = key(address)
        for (word in words) {
            val html = http.get(URL + enc(word)) ?: continue
            // A card name may carry the address or the hall after " - " ("Apotek Hotel - Austurstraeti 16"): either part alone is compared, never the two together.
            val same = cards(html).filter { c ->
                c.name.split(" - ").any { part -> InspectionMatcher.sameBusiness(name, part) } && postcodeAgrees(address, c.address)
            }
            val hit = same.firstOrNull { want != null && key(it.address) == want } ?: same.singleOrNull()?.takeIf { want == null || key(it.address) == null }
            if (hit != null) {
                InspectionMatcher.noteMatch(name, hit.name, hit.address)
                return toRecord(hit)
            }
        }
        return null
    }

    /** Icelandic postcodes have three digits; a card registered under another postcode ("801 Selfoss") is not the premises at "101 Reykjavik". */
    internal fun postcodeAgrees(a: String?, b: String?): Boolean {
        val re = Regex("(?<!\\d)(\\d{3})(?!\\d)")
        val x = a?.let { re.findAll(it).lastOrNull()?.value } ?: return true
        val y = b?.let { re.findAll(it).lastOrNull()?.value } ?: return true
        return x == y
    }

    private fun fold(s: String): String =
        java.text.Normalizer.normalize(s.lowercase(Locale.ROOT), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .replace('ð', 'd').replace('þ', 't').replace('æ', 'a').replace('ö', 'o')

    /** House number and the first five letters of the street ("myrar 31"), or null. */
    internal fun key(address: String?): String? {
        val head = fold(address?.substringBefore(',') ?: return null).trim()
        val after = Regex("^(\\D+?)\\s*(\\d+)\\s*[a-z]?$").find(head)
        if (after != null) return after.groupValues[2] + " " + after.groupValues[1].filter { it.isLetter() }.take(5)
        val before = Regex("^(\\d+)\\s*[a-z]?\\s+(\\D+)$").find(head) ?: return null
        return before.groupValues[1] + " " + before.groupValues[2].filter { it.isLetter() }.take(5)
    }

    internal fun cards(html: String): List<Card> =
        Regex("card-title\">(.*?)<small[^>]*>\\([\\d-]+\\)</small></h5>\\s*<h6[^>]*>(.*?)</h6>.*?<span>(\\d)</span>.*?Síðasta eftirlit:</strong>\\s*([^<]*)<", RegexOption.DOT_MATCHES_ALL)
            .scan(html).mapNotNull { m ->
                val d = icelandicDay(m.groupValues[4]) ?: return@mapNotNull null
                Card(htmlText(m.groupValues[1]), htmlText(m.groupValues[2].replace("<br>", " ")), m.groupValues[3].toInt(), d)
            }.toList()

    private val months = listOf("januar", "februar", "mars", "april", "mai", "juni", "juli", "agust", "september", "oktober", "november", "desember")

    internal fun icelandicDay(s: String): String? {
        val m = Regex("(\\d{1,2})\\.\\s*(\\S+)\\s+(\\d{4})").find(s.trim()) ?: return null
        val mo = months.indexOf(fold(m.groupValues[2])) + 1
        if (mo == 0) return null
        return "%s-%02d-%02d".format(Locale.ROOT, m.groupValues[3], mo, m.groupValues[1].toInt())
    }

    internal fun toRecord(c: Card): InspectionRecord? {
        val (status, word) = when (c.rating) {
            5 -> InspectionStatus.PASS to "Requirements met"
            4 -> InspectionStatus.PASS to "A few issues"
            3 -> InspectionStatus.CONDITIONAL to "Issues"
            2 -> InspectionStatus.FAIL to "Urgent issues"
            1 -> InspectionStatus.CLOSED to "Partly shut down"
            0 -> InspectionStatus.CLOSED to "Shut down"
            else -> return null
        }
        val text = "Rating ${c.rating} of 5: $word"
        return InspectionRecord(
            "Reykjavik Public Health Authority", status, text, text, c.rating.toString(), c.date,
            listOf(InspectionEntry(c.date, text, status, null)), "https://reykjavik.is/heilbrigdiseftirlit/nidurstodur-heilbrigdiseftirlits",
        )
    }

    companion object { const val URL = "https://her.reykjavik.is/?q=" }
}

/** The sources of this file for the catalog. */
internal fun extraInspectionSources(http: InspectionHttp): List<FoodInspectionSource> =
    listOf(TennesseeSource(http), FssaiSource(http), CzechClosuresSource(http), KoreaHygieneSource(), ReykjavikHerSource(http))
