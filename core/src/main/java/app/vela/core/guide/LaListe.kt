package app.vela.core.guide

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import java.util.Locale

/** One restaurant pin of a La Liste city page: the page path is [href] (`/places/<slug>`), [crown] is "1" to "5" or "5p". */
@Serializable
data class LaListePin(val name: String, val score: Double, val crown: String, val href: String, val lat: Double, val lng: Double)

/** The parsed pins of one city page and the edition year the page names (null when it names none). */
@Serializable
data class LaListeCity(val pins: List<LaListePin>, val year: Int? = null)

/** One row of the shipped city table: the page slug (`france/paris`) and the mean position of its pins. */
data class LaListeCityRef(val slug: String, val lat: Double, val lng: Double)

/** The award row's content: score out of 100, the crown code, the edition year when the page gives one, the restaurant's page. */
@Serializable
data class LaListeAward(val score: Double, val crown: String, val year: Int? = null, val url: String? = null, val matchedName: String = "")

/**
 * Pure half of the La Liste award source (SPEC, Restaurant guide awards): the shipped city table, the city page's embedded pins, the strict
 * name-and-distance match and the award. No network here; [LaListeClient] wires it.
 */
object LaListe {
    const val BASE = "https://www.laliste.com"

    /** A place takes the nearest table city within this distance of its center; none means no row and no request. */
    const val CITY_RADIUS_M = 40_000.0

    /** A pin this close is the place whatever the names say (the guide writes romanized or native names the app may not share). */
    const val CLOSE_M = 30.0

    /** A pin this close is the place when the names agree. */
    const val NEAR_M = 100.0

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val CITY_SLUG = Regex("[a-z0-9-]{2,40}/[a-z0-9-]{2,40}")
    private val PLACE_PATH = Regex("/places/[A-Za-z0-9-]{1,120}")
    private val TITLE_YEAR = Regex("<title>[^<]*?\\b(20\\d\\d)\\b[^<]*</title>")
    private val PUBLISHED_YEAR = Regex("\"datePublished\":\"(20\\d\\d)\"")

    fun cityUrl(slug: String): String? = if (CITY_SLUG.matches(slug)) "$BASE/restaurants/$slug" else null

    // ---- the city table ----

    /** `slug<TAB>lat<TAB>lng` per line; `#` lines and malformed lines are skipped. */
    fun parseCities(text: String): List<LaListeCityRef> = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }.mapNotNull { l ->
        val f = l.split('\t')
        val lat = f.getOrNull(1)?.trim()?.toDoubleOrNull()
        val lng = f.getOrNull(2)?.trim()?.toDoubleOrNull()
        if (f.size >= 3 && CITY_SLUG.matches(f[0].trim()) && lat != null && lng != null) LaListeCityRef(f[0].trim(), lat, lng) else null
    }.toList()

    private const val CITY_RESOURCE = "/app/vela/core/guide/laliste_cities.tsv"

    /** Every city the guide has a page for (80 on 2026-12-05), read once from the shipped resource. */
    val cities: List<LaListeCityRef> by lazy {
        parseCities(runCatching { LaListe::class.java.getResourceAsStream(CITY_RESOURCE)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull().orEmpty())
    }

    /** The table city nearest to the position and within [CITY_RADIUS_M], or null. */
    fun cityFor(lat: Double, lng: Double, table: List<LaListeCityRef> = cities): LaListeCityRef? =
        table.map { it to GaultMillau.meters(lat, lng, it.lat, it.lng) }.filter { it.second <= CITY_RADIUS_M }.minByOrNull { it.second }?.first

    // ---- the city page ----

    /** The page's script text as the browser reads it: `\"` `\\` `\/` `\n` and `\uXXXX` resolved in one left-to-right pass (so `\\\"` is a backslash and a quote). */
    internal fun unescapeJs(s: String): String {
        if (!s.contains('\\')) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c != '\\' || i + 1 >= s.length) { out.append(c); i++; continue }
            when (val d = s[i + 1]) {
                '"', '\\', '/', '\'' -> { out.append(d); i += 2 }
                'n' -> { out.append('\n'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                'u' -> {
                    val code = if (i + 6 <= s.length) s.substring(i + 2, i + 6).toIntOrNull(16) else null
                    if (code != null) { out.append(code.toChar()); i += 6 } else { out.append(c); i++ }
                }
                else -> { out.append(c); i++ }
            }
        }
        return out.toString()
    }

    /** The text of the JSON array that starts at [start] (a `[`), string-aware, or null when it never closes. */
    private fun arrayAt(s: String, start: Int): String? {
        var depth = 0
        var inStr = false
        var esc = false
        var i = start
        while (i < s.length) {
            val c = s[i]
            if (inStr) {
                if (esc) esc = false else if (c == '\\') esc = true else if (c == '"') inStr = false
            } else when (c) {
                '"' -> inStr = true
                '[' -> depth++
                ']' -> { depth--; if (depth == 0) return s.substring(start, i + 1) }
            }
            i++
        }
        return null
    }

    /**
     * The city page's pins, or null when the page holds no pins array at all (a changed page is a failure, never an empty city).
     * The pins sit in the page's map component as `"pins":[{"name":..,"score":..,"crown":..,"href":..,"kind":"restaurant","location":{..}}]`
     * inside a script string. Only `kind` restaurant is kept; a restaurant the page lists without a position (two of Paris's 33) has no pin.
     */
    fun parseCity(body: String): LaListeCity? {
        val text = unescapeJs(body)
        var from = text.indexOf(PINS_KEY)
        while (from >= 0) {
            val arr = arrayAt(text, from + PINS_KEY.length - 1)?.let { runCatching { json.parseToJsonElement(it) as? JsonArray }.getOrNull() }
            if (arr != null && (arr.isEmpty() || (arr.first() as? JsonObject)?.containsKey("location") == true)) {
                return LaListeCity(arr.mapNotNull { pinOf(it) }, yearOf(body))
            }
            from = text.indexOf(PINS_KEY, from + 1)
        }
        return null
    }

    private const val PINS_KEY = "\"pins\":["

    private fun pinOf(e: kotlinx.serialization.json.JsonElement): LaListePin? {
        val o = e as? JsonObject ?: return null
        if ((o["kind"] as? JsonPrimitive)?.contentOrNull != "restaurant") return null
        val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val score = (o["score"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0.0 && it <= 100.0 } ?: return null
        val href = (o["href"] as? JsonPrimitive)?.contentOrNull?.takeIf { PLACE_PATH.matches(it) } ?: return null
        val loc = o["location"] as? JsonObject ?: return null
        val lat = (loc["lat"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in -90.0..90.0 } ?: return null
        val lng = (loc["lng"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it in -180.0..180.0 } ?: return null
        val crown = (o["crown"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        return LaListePin(name, score, crown, href, lat, lng)
    }

    /** The edition year the page names in its title ("The best restaurants in Paris in 2027 | LaListe"), else its publish year; null when neither. */
    internal fun yearOf(body: String): Int? =
        (TITLE_YEAR.find(body)?.groupValues?.get(1) ?: PUBLISHED_YEAR.find(body)?.groupValues?.get(1))?.toIntOrNull()?.takeIf { it in 2000..2100 }

    // ---- matching ----

    /** Words that make a venue a SIBLING of a restaurant ("Septime La Cave"): such a name never takes a restaurant's award by position alone. */
    private val SIBLING = setOf(
        "cave", "bar", "cafe", "coffee", "wine", "vins", "bakery", "boulangerie", "patisserie", "epicerie", "deli", "shop", "store",
        "annex", "annexe", "cellar", "lounge", "rooftop", "terrace", "terrasse", "hotel", "express", "takeaway", "market",
    )

    /** A dash with a space on at least one side: " - ", " -Sushi Namba", also the en and em dashes. */
    private val DASH = Regex("\\s+[-\\u2013\\u2014]\\s*|\\s*[-\\u2013\\u2014]\\s+")

    /**
     * The names a pin answers to, each with whether it LEADS: the whole name and its first side lead, later sides do not
     * ("Pavillon Ledoyen - Yannick Alleno" is the house then the chef; "L'Abysse - Pavillon Ledoyen" is the dining room then its house).
     * A hyphen with no space around it ("Jean-Francois") never splits.
     */
    internal fun pinNames(name: String): List<Pair<String, Boolean>> {
        val parts = name.split(DASH).map { it.trim() }.filter { it.isNotEmpty() }
        val all = listOf(name.trim() to true) + parts.mapIndexed { i, p -> p to (i == 0) }
        return all.filter { it.first.isNotEmpty() }.distinctBy { it.first }
    }

    /**
     * The pin that is this place, or null. A pin counts when it is within [NEAR_M] and one of its names is the same name as one of the
     * place's [names] (the shown and the native one; the guide's tiers, [GaultMillau.tier], the close-name tier capped at 80 m). A pin
     * is ranked by its best tier, a name that leads its page name beating one that only trails it ("Pavillon Ledoyen" is the house of
     * two pins and leads one); the best rank must be held by exactly ONE pin. With no name agreeing, the single pin within [CLOSE_M]
     * is the place only when the place's names and the pin's name share no script (a Japanese name against a Latin one: the guide may
     * romanize what the app writes natively); two names in one script must agree. A sibling-venue name (cave, bar, cafe...) or a second
     * pin that close also gives no row. No guess when unsure.
     */
    fun pick(names: List<String>, lat: Double, lng: Double, pins: List<LaListePin>): LaListePin? {
        val placeTokens = names.map { GaultMillau.tokens(it) }.filter { it.isNotEmpty() }
        if (placeTokens.isEmpty() || !lat.isFinite() || !lng.isFinite()) return null
        val near = pins.map { it to GaultMillau.meters(lat, lng, it.lat, it.lng) }.filter { it.second <= NEAR_M }
        if (near.isEmpty()) return null
        val ranked = near.mapNotNull { (p, d) ->
            val names2 = pinNames(p.name)
            var bestRank = Int.MAX_VALUE
            var bestMax = 0.0
            for (a in placeTokens) for ((n, lead) in names2) {
                val t = GaultMillau.tier(a, GaultMillau.tokens(n)) ?: continue
                val rank = t.ordinal * 2 + if (lead) 0 else 1
                if (rank < bestRank) { bestRank = rank; bestMax = t.maxM }
            }
            if (bestRank == Int.MAX_VALUE || d > minOf(NEAR_M, bestMax)) null else p to bestRank
        }
        if (ranked.isNotEmpty()) {
            val top = ranked.minOf { it.second }
            return ranked.filter { it.second == top }.singleOrNull()?.first
        }
        if (placeTokens.any { t -> t.any { it in SIBLING } }) return null
        val only = near.filter { it.second <= CLOSE_M }.singleOrNull()?.first ?: return null
        val placeScripts = scriptsOf(names)
        val pinScripts = scriptsOf(listOf(only.name))
        return if (placeScripts.isNotEmpty() && pinScripts.isNotEmpty() && placeScripts.none { it in pinScripts }) only else null
    }

    /** The scripts the letters of [names] are written in; the Japanese kana and Han share one group, digits and punctuation count for none. */
    internal fun scriptsOf(names: List<String>): Set<String> {
        val out = HashSet<String>()
        for (n in names) n.codePoints().filter { Character.isLetter(it) }.forEach { cp ->
            out += when (val sc = Character.UnicodeScript.of(cp)) {
                Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA -> "CJK"
                else -> sc.name
            }
        }
        return out
    }

    /** The row for [pin] on a page of edition [year]; the page link is a `/places/` path on the guide's own host only. */
    fun award(pin: LaListePin, year: Int?): LaListeAward =
        LaListeAward(pin.score, pin.crown, year, if (PLACE_PATH.matches(pin.href)) BASE + pin.href else null, pin.name)

    /** Crowns of a code: "4" is (4, false), "5p" is (5, true); null for a code that names no crown count. */
    fun crowns(code: String): Pair<Int, Boolean>? {
        val plus = code.endsWith("p", ignoreCase = true)
        val n = code.removeSuffix("p").removeSuffix("P").toIntOrNull()?.takeIf { it in 1..5 } ?: return null
        return n to plus
    }

    /** "96.0" or "99.5": one decimal, as the guide prints scores. */
    fun scoreText(score: Double): String = String.format(Locale.ROOT, "%.1f", score)
}
