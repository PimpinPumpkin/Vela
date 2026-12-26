package app.vela.core.guide

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import java.text.Normalizer
import java.util.Locale
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** The guide's search settings as its own search page embeds them: the search host, the public search-only key, and the base URL per covered country (lowercase ISO code). */
@Serializable
data class GmConfig(val host: String, val key: String, val countries: Map<String, String>)

/** One restaurant of a search reply. [slug] is the page path the site builds its own links from; [externalUrl] is set where the country runs its own site. */
data class GmHit(
    val slug: String?,
    val title: String,
    val mark: Double?,
    val toques: Int?,
    val year: Int?,
    val lat: Double?,
    val lng: Double?,
    val distanceM: Double?,
    val externalUrl: String?,
)

/** The award row's content: score out of 20, toques (6 = five gold toques), guide year when the guide gives one, the restaurant's page. */
@Serializable
data class GaultMillauAward(val mark: Double, val toques: Int, val year: Int? = null, val url: String? = null, val matchedName: String = "")

/**
 * Pure half of the Gault&Millau award source (SPEC, Restaurant guide awards): the search page's embedded settings, the search request, the reply,
 * the strict name-and-distance match and the award. No network here; [GaultMillauClient] wires it.
 */
object GaultMillau {
    const val SEARCH_PAGE_URL = "https://www.gaultmillau.com/search"

    /** The geo query's radius; the site's own index geocodes the restaurant, Google pins it, and the two sit within a few tens of meters. */
    const val RADIUS_M = 300

    /** Countries the guide has a restaurant index for, used as the gate until the search page has been read once. */
    val DEFAULT_COUNTRIES = setOf("at", "be", "hr", "cz", "fr", "ge", "de", "hu", "jp", "lu", "ma", "nl", "pl", "sa", "rs", "sk", "si", "ch", "tr")

    /** Every indexed country has an English restaurant index (`fr-restaurant-en`, `jp-restaurant-en`); there is none for the US or Canada. */
    fun indexFor(cc: String): String = "${cc.lowercase(Locale.ROOT)}-restaurant-en"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val PROPS = Regex("""react-props-value="([^"]*)"""")
    private val SLUG = Regex("""[A-Za-z0-9][A-Za-z0-9-]{0,120}""")

    /** The settings blob of the search page (the one `react-props-value` attribute that holds `meili`), or null when the page changed shape. */
    fun parseConfig(page: String): GmConfig? {
        for (m in PROPS.findAll(page)) {
            val raw = unescapeHtml(m.groupValues[1])
            if (!raw.contains("\"meili\"")) continue
            val root = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: continue
            val meili = root["meili"] as? JsonObject ?: continue
            val host = (meili["host"] as? JsonPrimitive)?.contentOrNull?.trimEnd('/') ?: continue
            val key = (meili["key"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            if (!isGuideHost(host)) continue
            val countries = LinkedHashMap<String, String>()
            for (c in (root["countries"] as? JsonArray).orEmpty()) {
                val o = c as? JsonObject ?: continue
                if ((o["indexed"] as? JsonPrimitive)?.booleanOrNull != true) continue
                val code = (o["code"] as? JsonPrimitive)?.contentOrNull?.lowercase(Locale.ROOT)?.takeIf { it.length == 2 } ?: continue
                val base = (o["baseUrl"] as? JsonPrimitive)?.contentOrNull?.trimEnd('/') ?: continue
                if (base.startsWith("https://")) countries[code] = base
            }
            if (countries.isEmpty()) continue
            return GmConfig(host, key, countries)
        }
        return null
    }

    /** The search host must be the guide's own (https, a gaultmillau.com name): the key is never sent anywhere else. */
    internal fun isGuideHost(url: String): Boolean {
        if (!url.startsWith("https://")) return false
        val host = url.removePrefix("https://").substringBefore('/').substringBefore(':').lowercase(Locale.ROOT)
        return host == "gaultmillau.com" || host.endsWith(".gaultmillau.com")
    }

    internal fun unescapeHtml(s: String): String {
        if (!s.contains('&')) return s
        val out = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '&') {
                val end = s.indexOf(';', i)
                if (end in (i + 2)..(i + 10)) {
                    val ent = s.substring(i + 1, end)
                    val ch: String? = when {
                        ent == "quot" -> "\""
                        ent == "amp" -> "&"
                        ent == "lt" -> "<"
                        ent == "gt" -> ">"
                        ent == "apos" -> "'"
                        ent.startsWith("#x") || ent.startsWith("#X") -> ent.substring(2).toIntOrNull(16)?.let { String(Character.toChars(it)) }
                        ent.startsWith("#") -> ent.substring(1).toIntOrNull()?.let { String(Character.toChars(it)) }
                        else -> null
                    }
                    if (ch != null) { out.append(ch); i = end + 1; continue }
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    /** The geo search body: nearest first, within [RADIUS_M], only the fields the row needs (no people, no address). */
    fun searchBody(lat: Double, lng: Double): String {
        val la = String.format(Locale.ROOT, "%.6f", lat)
        val ln = String.format(Locale.ROOT, "%.6f", lng)
        return "{\"q\":\"\",\"filter\":\"_geoRadius($la, $ln, $RADIUS_M)\",\"sort\":[\"_geoPoint($la, $ln):asc\"],\"limit\":10," +
            "\"attributesToRetrieve\":[\"url\",\"externalUrl\",\"title\",\"mark\",\"toques\",\"reviewYear\",\"_geo\",\"type\"]}"
    }

    /** The hits of a search reply, or null when it is not a search reply at all. */
    fun parseHits(body: String): List<GmHit>? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val hits = root["hits"] as? JsonArray ?: return null
        return hits.mapNotNull { h ->
            val o = h as? JsonObject ?: return@mapNotNull null
            val type = (o["type"] as? JsonPrimitive)?.contentOrNull
            if (type != null && type != "restaurant") return@mapNotNull null
            val title = (o["title"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val geo = o["_geo"] as? JsonObject
            GmHit(
                slug = (o["url"] as? JsonPrimitive)?.contentOrNull,
                title = title,
                mark = (o["mark"] as? JsonPrimitive)?.doubleOrNull,
                toques = (o["toques"] as? JsonPrimitive)?.intOrNull,
                year = (o["reviewYear"] as? JsonPrimitive)?.intOrNull,
                lat = (geo?.get("lat") as? JsonPrimitive)?.doubleOrNull,
                lng = (geo?.get("lng") as? JsonPrimitive)?.doubleOrNull,
                distanceM = (o["_geoDistance"] as? JsonPrimitive)?.doubleOrNull,
                externalUrl = (o["externalUrl"] as? JsonPrimitive)?.contentOrNull,
            )
        }
    }

    // ---- matching ----

    /** Words that name the kind of place, not the place: dropped before names are compared. */
    private val STOP = setOf(
        "restaurant", "restaurants", "restaurante", "ristorante", "restoran", "restavracija", "restauracja", "restaurace", "etterem",
        "the", "le", "la", "les", "l", "el", "il", "lo", "der", "die", "das", "de", "du", "des", "d", "di", "del", "van", "het",
    )

    /**
     * Words that turn a name into a SIBLING venue of the same house ("Septime" and "Septime La Cave" share an address): a name
     * that contains the other only by adding one of these is a different place, never a containment match.
     */
    private val SIBLING = setOf(
        "cave", "bar", "cafe", "coffee", "wine", "vins", "bakery", "boulangerie", "patisserie", "epicerie", "deli", "shop", "store",
        "annex", "annexe", "cellar", "lounge", "rooftop", "terrace", "terrasse", "hotel", "express", "takeaway", "market", "bistrot",
        "bistro", "brasserie", "pizzeria", "garden", "club",
    )

    /** Cuisine and kind words: a name made only of these ("Sushi", "Pizza Kitchen") contains half the street and never matches by containment. */
    private val GENERIC = setOf(
        "sushi", "pizza", "ramen", "kitchen", "grill", "cuisine", "food", "tapas", "steakhouse", "burger", "noodle", "noodles", "tempura",
        "yakitori", "izakaya", "kaiseki", "japanese", "french", "italian", "thai", "chinese", "indian", "house", "maison", "chez", "table",
        "bistro", "bistrot", "brasserie", "cafe", "bar",
    )

    internal fun tokens(name: String): List<String> {
        val plain = Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        return plain.lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim().split(' ')
            .filter { it.isNotEmpty() && it !in STOP }
    }

    /** The slug as a name ("sushi-sugaya" is "sushi sugaya"), without a numbered duplicate suffix ("ikarus-2"); a path like `node/18750` is no name. */
    internal fun slugName(slug: String?): String? {
        if (slug == null || !SLUG.matches(slug)) return null
        val s = slug.replace(Regex("-\\d+$"), "")
        return s.replace('-', ' ').takeIf { tokens(it).any { t -> t.any(Char::isLetter) } }
    }

    /** Match tiers, best first. */
    internal enum class Tier(val maxM: Double) { EXACT(RADIUS_M.toDouble()), CONTAINS(120.0), CLOSE(80.0) }

    /** How [a] (the place) relates to [b] (a guide name), or null when they are not the same name. */
    internal fun tier(a: List<String>, b: List<String>): Tier? {
        if (a.isEmpty() || b.isEmpty()) return null
        val ja = a.joinToString("")
        val jb = b.joinToString("")
        if (ja == jb) return Tier.EXACT
        val sa = a.toSet()
        val sb = b.toSet()
        val (small, big) = if (sa.size <= sb.size) sa to sb else sb to sa
        if (big.containsAll(small) && small.sumOf { it.length } >= 4 && small.any { it !in GENERIC } && (big - small).none { it in SIBLING }) {
            return Tier.CONTAINS
        }
        if (min(ja.length, jb.length) >= 5 && dice(ja, jb) >= 0.85) return Tier.CLOSE
        return null
    }

    private fun dice(a: String, b: String): Double {
        val ga = a.windowed(2).groupingBy { it }.eachCount()
        val gb = b.windowed(2).groupingBy { it }.eachCount()
        val shared = ga.entries.sumOf { (k, n) -> min(n, gb[k] ?: 0) }
        val total = (a.length - 1) + (b.length - 1)
        return if (total <= 0) 0.0 else 2.0 * shared / total
    }

    /**
     * The hit that is this place, or null. Every guide name of a hit (its title and its slug) is compared with every name of the place
     * ([names]: the shown name and the native one); a hit takes its best tier, and only within that tier's distance cap. The best tier
     * must be held by exactly ONE hit: two hits in it (two listings of one name, or two containments) answer null. No guess when unsure.
     */
    fun pick(names: List<String>, lat: Double, lng: Double, hits: List<GmHit>): GmHit? {
        val placeTokens = names.map { tokens(it) }.filter { it.isNotEmpty() }
        if (placeTokens.isEmpty()) return null
        val ranked = hits.mapNotNull { h ->
            val d = h.distanceM ?: if (h.lat != null && h.lng != null) meters(lat, lng, h.lat, h.lng) else return@mapNotNull null
            val guideTokens = listOfNotNull(h.title, slugName(h.slug)).map { tokens(it) }
            val best = placeTokens.flatMap { p -> guideTokens.mapNotNull { g -> tier(p, g) } }.minByOrNull { it.ordinal }
                ?: return@mapNotNull null
            if (d > best.maxM) null else h to best
        }
        val top = ranked.minByOrNull { it.second.ordinal }?.second ?: return null
        val inTop = ranked.filter { it.second == top }
        return inTop.singleOrNull()?.first
    }

    /** The row for [hit], or null when the guide gives it no score (an unrated listing has a null or zero mark). */
    fun award(hit: GmHit, baseUrl: String?): GaultMillauAward? {
        val mark = hit.mark?.takeIf { it > 0.0 && it <= 20.0 } ?: return null
        val toques = (hit.toques ?: 0).coerceIn(0, 6)
        val year = hit.year?.takeIf { it in 1970..2100 }
        return GaultMillauAward(mark, toques, year, pageUrl(hit, baseUrl), hit.title)
    }

    /**
     * The restaurant's page: the hit's own `externalUrl` where the country runs its own site, else the country's base URL plus
     * `/restaurant/<slug>` on the guide's own hosts only (measured: on the Benelux sites that path redirects to another restaurant).
     */
    fun pageUrl(hit: GmHit, baseUrl: String?): String? {
        hit.externalUrl?.trim()?.takeIf { it.startsWith("https://") && it.contains("gault", ignoreCase = true) }?.let { return it }
        val slug = hit.slug?.takeIf { SLUG.matches(it) } ?: return null
        val base = baseUrl?.trimEnd('/') ?: return null
        return if (isGuideHost(base)) "$base/restaurant/$slug" else null
    }

    /** "14.5" or "15". */
    fun markText(mark: Double): String =
        if (mark == Math.floor(mark)) mark.toLong().toString() else String.format(Locale.ROOT, "%.1f", mark)

    internal fun meters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) + cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * r * asin(sqrt(a))
    }

    // ---- which places ask ----

    private val NOT_RESTAURANT_TYPES = setOf("SUPERMARKET", "GROCERY", "CONVENIENCE", "LIQUOR", "LODGING", "HOTEL")
    private val NOT_RESTAURANT_WORDS = setOf("supermarket", "grocery", "convenience", "liquor", "market", "supermarche", "supermarkt", "supplier", "supply")
    private val FOOD_WORDS = Regex("""restaur|ristorant|brasserie|bistro|trattoria|osteria|izakaya|sushi|ramen|steakhouse|pizzeria|gastropub|diner|eatery|\u30ec\u30b9\u30c8\u30e9\u30f3|\u5c45\u9152\u5c4b|\u6599\u7406""")

    /** A restaurant by Google's own type for it, or by the words of its category, and no shop that sells food. */
    fun isRestaurant(category: String?, placeType: String?): Boolean {
        val types = placeType?.removePrefix("SearchResult.")?.split('_', '.').orEmpty()
        if (types.any { it in NOT_RESTAURANT_TYPES }) return false
        val words = Normalizer.normalize(category.orEmpty(), Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        if (words.split(Regex("[^\\p{L}]+")).any { it in NOT_RESTAURANT_WORDS }) return false
        return "RESTAURANT" in types || FOOD_WORDS.containsMatchIn(words)
    }

    /** More names an address may end in than the platform has for the country. */
    private val COUNTRY_NAMES = mapOf("tr" to listOf("Turkey", "T\u00fcrkiye", "Turkiye"), "cz" to listOf("Czechia", "Czech Republic"), "nl" to listOf("Netherlands", "The Netherlands"))

    /**
     * The covered country an address is in, by the country's name at its end (at its start in Japanese), in [language] or in
     * English. Null for any other country and for an address without one; such a place asks nothing.
     */
    fun countryOf(address: String?, language: String, covered: Set<String> = DEFAULT_COUNTRIES): String? {
        val parts = address?.split(',', '\u3001', '\uff0c', '\u060c')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.size > 1 } ?: return null
        val ends = setOf(parts.last(), parts.first())
        return covered.firstOrNull { cc ->
            val loc = Locale("", cc.uppercase(Locale.ROOT))
            (listOf(loc.getDisplayCountry(Locale.forLanguageTag(language)), loc.getDisplayCountry(Locale.ENGLISH)) + COUNTRY_NAMES[cc].orEmpty())
                .any { n -> ends.any { it.equals(n, ignoreCase = true) } }
        }
    }
}
