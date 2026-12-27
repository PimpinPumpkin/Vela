package app.vela.core.area

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URLEncoder
import java.text.Normalizer

/** Season lines and the three-level popularity of the "When to visit" card, as Google Travel states them. */
data class TravelSeasons(val popularity: Map<Int, Int>, val peakMonths: List<Int>, val offMonths: List<Int>)

/**
 * Google Travel's own "When to visit" module (Flights Explore, the card behind a destination), two keyless batchexecute POSTs
 * with no cookies and no account:
 *  1. `H028ib`, the destination autocomplete: `["Manila, Philippines",[1,2,3,4],null,[1,1,1],4]` returns candidates
 *     `[type, label, name, description, "/m/0195pd", ...]`; type 3 is a city and the fifth field is its Knowledge Graph id.
 *  2. `JnCqBe`, `[null,"/m/0195pd",month]`: field 3 is Google's peak-season line ("Oct, Dec – Feb"), field 4 the off-season line,
 *     field 5 twelve rows `[month, lowF, highF, icon, crowdLevel 1..3, null, rain]`. The lines are the server's text, so
 *     peaks with gaps need no rule on our side; the crowd level is the card's one-to-three dots.
 * The hotels call (`axSywf`, a 1 to 5 crowd per month) cannot reproduce those lines for gapped peaks and is not used.
 */
object TravelWhenToVisit {
    private const val BASE = "https://www.google.com/_/FlightsFrontendUi/data/batchexecute?rpcids="
    private const val TAIL = "&source-path=%2Ftravel%2Fexplore&bl=boq_travel-frontend-flights-ui_20261120.01_p1&hl=en&gl=us" +
        "&soc-app=162&soc-platform=1&soc-device=1&rt=c"
    const val AUTOCOMPLETE_URL = BASE + "H028ib" + TAIL
    const val WHEN_URL = BASE + "JnCqBe" + TAIL

    /** Autocomplete type of a city candidate. */
    private const val TYPE_CITY = 3

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun form(rpc: String, inner: String): String {
        fun js(s: String) = "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        return "f.req=" + URLEncoder.encode("[[[\"$rpc\",${js(inner)},null,\"generic\"]]]", "UTF-8") + "&"
    }

    /** The POST body asking the destination autocomplete about [query]. */
    fun autocompleteBody(query: String): String {
        val safe = query.replace("\\", "\\\\").replace("\"", "\\\"")
        return form("H028ib", "[\"$safe\",[1,2,3,4],null,[1,1,1],4]")
    }

    /** The POST body asking the "When to visit" module about the Knowledge Graph id [mid] for [month] (1..12, the first row). */
    fun whenBody(mid: String, month: Int): String = form("JnCqBe", "[null,\"${mid.replace("\"", "")}\",$month]")

    /**
     * The destination texts to try, best first: "Cartagena, Colombia" (the name and the last address part, the country) and the bare
     * name. The autocomplete answers nothing for a longer region chain, and a bare "Cartagena" can pick another country's town,
     * so the name is checked against the pick (see [parseMid]).
     */
    fun autocompleteQueries(name: String, address: String?): List<String> {
        val n = name.trim()
        val country = address?.split(',')?.map { it.trim() }?.lastOrNull { it.isNotEmpty() && it.none(Char::isDigit) && !it.equals(n, ignoreCase = true) }
        return listOfNotNull(country?.let { "$n, $it" }, n).distinct()
    }

    /**
     * The Knowledge Graph id of the first city candidate whose own name is [name] (accents and case ignored); null for an empty
     * answer, a wrong shape or no such city (a neighborhood has none, so it gets no card).
     */
    fun parseMid(reply: String, name: String): String? {
        val candidates = (payload(reply, "H028ib") as? JsonArray)?.getOrNull(0) as? JsonArray ?: return null
        val want = plain(name)
        for (c in candidates) {
            val head = ((c as? JsonArray)?.getOrNull(0) as? JsonArray) ?: continue
            if ((head.getOrNull(0) as? JsonPrimitive)?.intOrNull != TYPE_CITY) continue
            val label = (head.getOrNull(2) as? JsonPrimitive)?.contentOrNull ?: (head.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: continue
            val mid = (head.getOrNull(4) as? JsonPrimitive)?.contentOrNull ?: continue
            if (plain(label) == want && mid.startsWith("/")) return mid
        }
        return null
    }

    /** One city-type candidate of the destination autocomplete: its label ("Winnipeg, Manitoba, Canada"), its own name, the line
     *  under it ("City in Manitoba, Canada") and its Knowledge Graph id. The reply carries no coordinates. */
    class Destination(val label: String, val name: String, val description: String?, val mid: String)

    /** Every city-type (type 3) candidate of an autocomplete [reply], in Google's order; empty for an empty answer or another shape. */
    fun destinations(reply: String): List<Destination> {
        val candidates = (payload(reply, "H028ib") as? JsonArray)?.getOrNull(0) as? JsonArray ?: return emptyList()
        return candidates.mapNotNull { c ->
            val head = ((c as? JsonArray)?.getOrNull(0) as? JsonArray) ?: return@mapNotNull null
            if ((head.getOrNull(0) as? JsonPrimitive)?.intOrNull != TYPE_CITY) return@mapNotNull null
            val label = (head.getOrNull(1) as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            val name = (head.getOrNull(2) as? JsonPrimitive)?.contentOrNull ?: label.substringBefore(',')
            val mid = (head.getOrNull(4) as? JsonPrimitive)?.contentOrNull?.takeIf { it.startsWith("/") } ?: return@mapNotNull null
            Destination(label, name, (head.getOrNull(3) as? JsonPrimitive)?.contentOrNull, mid)
        }
    }

    private val US_STATES = mapOf(
        "AL" to "Alabama", "AK" to "Alaska", "AZ" to "Arizona", "AR" to "Arkansas", "CA" to "California", "CO" to "Colorado", "CT" to "Connecticut",
        "DE" to "Delaware", "DC" to "District of Columbia", "FL" to "Florida", "GA" to "Georgia", "HI" to "Hawaii", "ID" to "Idaho", "IL" to "Illinois",
        "IN" to "Indiana", "IA" to "Iowa", "KS" to "Kansas", "KY" to "Kentucky", "LA" to "Louisiana", "ME" to "Maine", "MD" to "Maryland",
        "MA" to "Massachusetts", "MI" to "Michigan", "MN" to "Minnesota", "MS" to "Mississippi", "MO" to "Missouri", "MT" to "Montana",
        "NE" to "Nebraska", "NV" to "Nevada", "NH" to "New Hampshire", "NJ" to "New Jersey", "NM" to "New Mexico", "NY" to "New York",
        "NC" to "North Carolina", "ND" to "North Dakota", "OH" to "Ohio", "OK" to "Oklahoma", "OR" to "Oregon", "PA" to "Pennsylvania",
        "RI" to "Rhode Island", "SC" to "South Carolina", "SD" to "South Dakota", "TN" to "Tennessee", "TX" to "Texas", "UT" to "Utah",
        "VT" to "Vermont", "VA" to "Virginia", "WA" to "Washington", "WV" to "West Virginia", "WI" to "Wisconsin", "WY" to "Wyoming",
    )
    private val CA_PROVINCES = mapOf(
        "BC" to "British Columbia", "MB" to "Manitoba", "NB" to "New Brunswick", "NL" to "Newfoundland and Labrador", "NS" to "Nova Scotia",
        "ON" to "Ontario", "PE" to "Prince Edward Island", "QC" to "Quebec", "SK" to "Saskatchewan", "YT" to "Yukon",
        "NT" to "Northwest Territories", "NU" to "Nunavut", "AB" to "Alberta",
    )

    /** The place a travel lookup is for: its [name], the English name of its country ([country], [iso]) and its first-level region spelled out. */
    class Where(val name: String, val iso: String?, val country: String?, val region: String?)

    /**
     * What the lookup knows about a place: the country from the address's tail or else the point ([iso]), the region from the address
     * ("MB" is Manitoba, "CO" Colorado, an address that already spells it out is kept). Codes are spelled out because the autocomplete
     * answers "Denver, Colorado, USA" and "Winnipeg, Manitoba, Canada" but nothing for "Denver, CO, USA" or "Winnipeg, MB, Canada".
     */
    fun whereIs(name: String, address: String?, location: app.vela.core.model.LatLng?): Where {
        val n = name.trim()
        val iso = app.vela.core.safety.SafetyPlaceCountry.isoOf(address)
            ?: location?.let { app.vela.core.safety.SafetyCountryOutlines.isoAt(it.lat, it.lng) }
        // The country is written as the address writes it ("Antigua and Barbuda"), else by its English name for the code ("United States").
        val tail = address?.split(',')?.lastOrNull()?.trim()?.filter { !it.isDigit() }?.trim()
        val country = tail?.takeIf { AreaNames.isCountry(it) && it.length > 3 }
            ?: iso?.let { java.util.Locale("", it).getDisplayCountry(java.util.Locale.ENGLISH).takeIf { c -> c.isNotBlank() && c != it } }
        val codes = if (iso == "US") US_STATES else if (iso == "CA") CA_PROVINCES else emptyMap()
        // The first-level region is the address part next to the country ("Halifax Regional Municipality, NS, Canada" is Nova Scotia,
        // "Corman Park No. 344, SK, Canada" Saskatchewan); an address with no country part ("CO", "Colorado") ends on it.
        val parts = address.orEmpty().split(',').map { it.trim().filter { c -> !c.isDigit() }.trim() }.filter { it.isNotEmpty() }
        val withoutCountry = if (parts.isNotEmpty() && AreaNames.isCountry(parts.last())) parts.dropLast(1) else parts
        var region: String? = null
        val last = withoutCountry.lastOrNull()
        if (last != null && !last.equals(n, ignoreCase = true) && last.length <= 40) {
            region = codes[last.uppercase()] ?: if (last.length <= 3 && last == last.uppercase()) null else last
        }
        return Where(n, iso, country, region)
    }

    /**
     * The autocomplete texts to try, best first: "Name, Country", "Name, Region, Country", "Name, Region", the bare "Name". A longer
     * chain with a code ("Winnipeg, MB, Canada") answers nothing, and the bare name alone can pick another country's town, so
     * every candidate is checked against the place ([pick]). A place of the same name as its region ("New York") skips the region forms.
     */
    fun lookupQueries(w: Where): List<String> {
        val region = w.region?.takeUnless { plain(it) == plain(w.name) }
        return listOfNotNull(
            w.country?.let { "${w.name}, $it" },
            if (region != null && w.country != null) "${w.name}, $region, ${w.country}" else null,
            region?.let { "${w.name}, $it" },
            w.name,
        ).distinct()
    }

    /** The country a candidate sits in: the label's last part when it names one, an American state or a Canadian province; null when the label says nothing. */
    internal fun destinationIso(d: Destination): String? {
        if (d.label.count { it == ',' } == 0) return null
        val last = d.label.split(',').map { it.trim() }.last()
        // "Georgia" ends the labels of Tbilisi and of Atlanta alike: it names no country here.
        if (last.equals("Georgia", ignoreCase = true)) return null
        if (US_STATES.values.any { it.equals(last, ignoreCase = true) }) return "US"
        if (CA_PROVINCES.values.any { it.equals(last, ignoreCase = true) }) return "CA"
        return app.vela.core.safety.SafetyPlaceCountry.isoOf(last)
    }

    /** Google's destination can carry the administrative name of a city ("Malmö Municipality", "Kaohsiung City"): the place's own name plus one such word is the same city. */
    private fun sameName(candidate: String, name: String): Boolean {
        val c = plain(candidate)
        val n = plain(name)
        return c == n || c == n + "city" || c == n + "municipality" || c == "cityof" + n
    }

    /** True for a label that is the name and its country alone ("Tokyo, Japan"): a city with a region in its label is another place than a state of that name. */
    private fun namesCountryOnly(d: Destination): Boolean {
        val parts = d.label.split(',').map { it.trim() }
        return parts.size == 2 && AreaNames.isCountry(parts[1])
    }

    /**
     * The candidate that is the place itself: its name (accents and case ignored), never a namesake in another country (a candidate whose
     * label names a different country is dropped), and of those the one that also names the place's region, else Google's first.
     * [cityOnly] (for a place Google types as a region, such as Tokyo's prefecture) accepts only a line that starts with "City" or "Capital" on a label of the name and its country alone ("Tokyo, Japan"; never "Washington, District of Columbia" for the state).
     */
    fun pick(candidates: List<Destination>, w: Where, cityOnly: Boolean = false): Destination? {
        val fit = candidates.filter { d ->
            sameName(d.name, w.name) &&
                (w.iso == null || destinationIso(d).let { it == null || it == w.iso }) &&
                (!cityOnly || (d.description?.let { it.startsWith("City") || it.startsWith("Capital") } == true && namesCountryOnly(d)))
        }
        val region = w.region?.let { plain(it) }
        fit.firstOrNull { d -> region != null && plain(d.label + " " + d.description.orEmpty()).contains(region) }?.let { return it }
        // VERIFY: where the place's state or province is known, a same-named city of another state is another place (Manchester in
        // Pennsylvania, not the one in New Hampshire); no card is better than another place's numbers.
        if (w.region != null && (US_STATES.values + CA_PROVINCES.values).any { it.equals(w.region, ignoreCase = true) }) return null
        return fit.firstOrNull()
    }

    /**
     * QUALIFY: the name followed by what is known of where it is, "Manchester, Pittsburgh, Pennsylvania, United States": the city part of
     * the [address] (when it is not the name), the region spelled out and the country. A part the name already holds is left out.
     */
    fun qualifiedName(name: String, address: String?, location: app.vela.core.model.LatLng?): String {
        val n = name.trim()
        val w = whereIs(n, address, location)
        val parts = address.orEmpty().split(',').map { it.trim().filter { c -> !c.isDigit() }.trim() }.filter { it.isNotEmpty() }
        val noCountry = if (parts.isNotEmpty() && AreaNames.isCountry(parts.last())) parts.dropLast(1) else parts
        val city = if (noCountry.size >= 2) noCountry[noCountry.size - 2] else null
        val chain = ArrayList<String>()
        for (p in listOfNotNull(city, w.region, w.country)) {
            if (plain(n).contains(plain(p)) || chain.any { plain(it) == plain(p) }) continue
            chain += p
        }
        return (listOf(n) + chain).joinToString(", ")
    }

    /** What a lookup did, step by step (for the log): the texts asked, the id chosen and the seasons. */
    class Lookup(val seasons: TravelSeasons?, val queries: List<String>, val chosen: Destination?, val failure: String?)

    /**
     * The whole lookup for one place: each text of [lookupQueries] goes to the autocomplete through [post] (which sends one POST
     * and returns the body, or null), the first candidate that [pick] accepts goes to the "When to visit" call, and a candidate Google
     * gives no peak line for lets the next text try. Stops at the first answer.
     */
    fun lookup(name: String, address: String?, location: app.vela.core.model.LatLng?, month: Int, cityOnly: Boolean = false, post: (String, String) -> String?): Lookup {
        val w = whereIs(name, address, location)
        val asked = ArrayList<String>()
        var chosen: Destination? = null
        var failure = "no candidate"
        for (q in lookupQueries(w)) {
            asked += q
            val reply = post(AUTOCOMPLETE_URL, autocompleteBody(q))
            if (reply == null) { failure = "autocomplete failed"; continue }
            val d = pick(destinations(reply), w, cityOnly) ?: continue
            chosen = d
            val seasons = post(WHEN_URL, whenBody(d.mid, month))?.let { parse(it) }
            if (seasons != null) return Lookup(seasons, asked, d, null)
            failure = "no peak line"
        }
        return Lookup(null, asked, chosen, failure)
    }

    /** The season lines and the dots of a `JnCqBe` reply; null for any other shape or a destination Google gives no peak line. */
    fun parse(reply: String): TravelSeasons? {
        val root = payload(reply, "JnCqBe") as? JsonArray ?: return null
        val peak = monthsOf((root.getOrNull(3) as? JsonPrimitive)?.contentOrNull)
        val off = monthsOf((root.getOrNull(4) as? JsonPrimitive)?.contentOrNull)
        if (peak.isEmpty()) return null
        val levels = HashMap<Int, Int>()
        (root.getOrNull(5) as? JsonArray)?.forEach { row ->
            val r = row as? JsonArray ?: return@forEach
            val month = (r.getOrNull(0) as? JsonPrimitive)?.intOrNull ?: return@forEach
            val level = (r.getOrNull(4) as? JsonPrimitive)?.intOrNull ?: return@forEach
            if (month in 1..12 && level in 1..3) levels[month] = level
        }
        val dots = (1..12).associateWith { levels[it] ?: if (it in peak) 3 else if (it in off) 1 else 2 }
        return TravelSeasons(dots, peak, off)
    }

    /** Months of a season line: "Oct, Dec – Feb" is 10, 12, 1, 2; a range wraps the year end; spaces of any width are ignored. */
    internal fun monthsOf(line: String?): List<Int> {
        val out = sortedSetOf<Int>()
        for (piece in line.orEmpty().filter { !it.isWhitespace() && !Character.isSpaceChar(it) }.split(',')) {
            val ends = piece.split('–', '-').map { ClimateOrder.monthNumber(it) ?: return emptyList() }
            when (ends.size) {
                1 -> out += ends[0]
                2 -> { var m = ends[0]; out += m; while (m != ends[1]) { m = m % 12 + 1; out += m } }
                else -> return emptyList()
            }
        }
        return out.toList()
    }

    private fun plain(s: String) = Normalizer.normalize(s.trim(), Normalizer.Form.NFD).filter { it.isLetterOrDigit() }.lowercase()

    /** The payload of the reply's `wrb.fr` row for [rpc]. */
    private fun payload(reply: String, rpc: String) = runCatching {
        val line = reply.lineSequence().firstOrNull { it.startsWith("[[\"wrb.fr\",\"$rpc\"") } ?: return@runCatching null
        val text = ((json.parseToJsonElement(line) as? JsonArray)?.getOrNull(0) as? JsonArray)?.getOrNull(2)
            ?.let { (it as? JsonPrimitive)?.contentOrNull } ?: return@runCatching null
        json.parseToJsonElement(text)
    }.getOrNull()

    /**
     * The destination text the hotels call was asked for before: kept for [autocompleteQueries]'s callers that want the address
     * chain ("Cartagena, Bolivar, Colombia"); an address that starts with the name is used as it is, a street address (a digit) is left out.
     */
    fun queryName(name: String, address: String?): String {
        val n = name.trim()
        val tail = address?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() && it.none(Char::isDigit) && !it.equals(n, ignoreCase = true) }
            ?.takeLast(2).orEmpty()
        return if (tail.isEmpty()) n else (listOf(n) + tail).joinToString(", ")
    }
}
