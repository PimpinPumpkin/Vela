package app.vela.core.placedata

import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.text.Normalizer

/**
 * Decides whether a candidate a keyless source returned IS the place the sheet is showing. A name
 * alone is not enough: Bing's first card was a different branch of the same chain 3 times in 20
 * and a bike-parking lot beside a station once. A candidate is accepted only when its normalized
 * name matches AND (its street address matches OR it sits within [MAX_DISTANCE_M] of the place).
 */
object PlaceMatcher {
    const val MAX_DISTANCE_M = 75.0
    const val MAX_ADDRESS_DISTANCE_M = 3000.0

    /** [confidence] is 0..1 and only meaningful when [accepted]; 0 otherwise. */
    data class Result(
        val accepted: Boolean,
        val confidence: Double,
        val nameScore: Double,
        val addressMatch: Boolean,
        val distanceM: Double?,
    )

    private val MARKS = Regex("\\p{Mn}+")
    private val PAREN = Regex("\\([^)]*\\)")
    // Letters and digits of ANY script: a Japanese or Cyrillic name used to strip to "" (never matched)
    // and two unrelated non-Latin names sharing a digit both read "1" (matched).
    private val NON_ALNUM = Regex("[^\\p{L}\\p{N}]+")
    private val DROP = setOf("the", "inc", "llc", "ltd")
    private val SUFFIX = mapOf(
        "street" to "st", "st" to "st", "avenue" to "ave", "ave" to "ave", "boulevard" to "blvd", "blvd" to "blvd",
        "drive" to "dr", "dr" to "dr", "road" to "rd", "rd" to "rd", "lane" to "ln", "ln" to "ln", "court" to "ct",
        "ct" to "ct", "place" to "pl", "pl" to "pl", "way" to "way", "highway" to "hwy", "hwy" to "hwy",
        "parkway" to "pkwy", "pkwy" to "pkwy", "circle" to "cir", "cir" to "cir",
    )
    private val DIR = mapOf("north" to "n", "south" to "s", "east" to "e", "west" to "w")

    fun normalizeName(s: String): String {
        val t = MARKS.replace(Normalizer.normalize(app.vela.core.util.PlaceNames.trading(s).lowercase(), Normalizer.Form.NFD), "")
            .replace(PAREN, " ").replace("&", " and ").replace("'", "").replace("’", "")
        return NON_ALNUM.split(t).filter { it.isNotEmpty() && it !in DROP }.joinToString(" ")
    }

    /** 1.0 for equal normalized names, 0.75 when the candidate is a shortened form of the place
     *  ("Davis Station" for "Davis Amtrak Station": 2+ words, at least 60% of the place's words),
     *  else 0. A candidate that merely CONTAINS the place name ("BikeLink : Davis Amtrak Station
     *  (North Parking)") is a different thing and scores 0. */
    fun nameScore(placeName: String, candidateName: String): Double {
        val p = normalizeName(placeName).split(' ').filter { it.isNotEmpty() }
        val c = normalizeName(candidateName).split(' ').filter { it.isNotEmpty() }
        if (p.isEmpty() || c.isEmpty()) return 0.0
        if (p == c) return 1.0
        if (c.distinct().size >= 2 && p.containsAll(c) && c.size >= 0.6 * p.size) return 0.75
        return 0.0
    }

    /** House number plus street name up to its suffix ("620 g st"), or null without a number. */
    internal fun streetKey(address: String?): String? {
        val first = address?.substringBefore(',')?.lowercase()?.replace(Regex("[.#]"), " ") ?: return null
        val toks = first.split(Regex("\\s+")).filter { it.isNotEmpty() }.map { DIR[it] ?: it }
        if (toks.size < 2 || !toks[0][0].isDigit()) return null
        // The street's own name starts at token 1, so a suffix word there ("Court St", "St. Charles
        // Ave", "Highway 50") is part of the name, not the end of it: the search starts at token 2.
        val end = (2 until toks.size).firstOrNull { toks[it] in SUFFIX }
        val street = (if (end != null) toks.subList(1, end).plus(SUFFIX.getValue(toks[end])) else toks.drop(1))
            .mapIndexed { i, t -> if (i == 0) SUFFIX[t] ?: t else t }
        return (listOf(toks[0]) + street).joinToString(" ")
    }

    fun sameAddress(a: String?, b: String?): Boolean {
        val ka = streetKey(a) ?: return false
        return ka == streetKey(b)
    }

    private val STREET_TYPE = setOf(
        "rue", "street", "st", "avenue", "ave", "av", "boulevard", "blvd", "bd", "drive", "dr", "road", "rd", "lane", "ln", "court", "ct", "place", "pl", "way",
        "highway", "hwy", "parkway", "pkwy", "circle", "cir", "chemin", "ch", "allee", "impasse", "quai", "cours", "square", "calle", "avenida", "via",
    )
    private val STREET_FILLER = setOf("de", "du", "des", "la", "le", "les", "l", "d", "of", "the", "and", "et", "n", "s", "e", "w", "north", "south", "east", "west")

    /** House number plus the street's own words without its type ("Rue", "Boulevard", "Bd", "St"), so "172 Boulevard Saint-Germain" and "172 Bd Saint-Germain" agree; null without a number or a name. */
    internal fun looseStreetKey(address: String?): String? {
        val first = address?.substringBefore(',') ?: return null
        val toks = MARKS.replace(Normalizer.normalize(first.lowercase(java.util.Locale.ROOT), Normalizer.Form.NFD), "")
            .split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }
        val number = toks.firstOrNull()?.takeWhile { it.isDigit() }?.takeIf { it.isNotEmpty() } ?: return null
        val rest = toks.drop(1).mapIndexedNotNull { i, t ->
            when {
                t == "st" && i < toks.size - 2 -> "saint" // "St Germain" is a saint, "Market St" a street
                t == "ste" -> "sainte"
                t in STREET_TYPE || t in STREET_FILLER -> null
                else -> t
            }
        }
        return rest.takeIf { it.isNotEmpty() }?.let { "$number ${it.joinToString(" ")}" }
    }

    /** The same house number and street, in either spelling ([sameAddress] or [looseStreetKey]): "Rue X" and "X St", "Bd" and "Blvd". */
    internal fun sameStreet(a: String?, b: String?): Boolean =
        sameAddress(a, b) || looseStreetKey(a)?.let { it == looseStreetKey(b) } == true

    /** How close a branch-named candidate ([branchNameScore]) must sit, on top of the same street address. */
    const val BRANCH_MAX_M = 150.0

    // A longer name ending in one of these is a department or another thing at the same address ("Target Optical", "Safeway
    // Pharmacy", "Davis Food Co-op Cafe", a parking lot), never the same business with a branch qualifier.
    private val PART_WORDS = setOf(
        "pharmacy", "rx", "optical", "optician", "vision", "photo", "fuel", "gas", "station", "tire", "tires", "auto", "automotive",
        "bank", "atm", "cafe", "coffee", "bar", "kitchen", "grill", "bakery", "deli", "florist", "floral", "garden", "liquor",
        "wine", "beer", "spirits", "clinic", "mobile", "wireless", "parking", "garage", "lot", "entrance", "charging", "charger",
        "pickup", "salon", "express",
    )

    private val TRAILING_FILLER = setOf("supermarket", "supermarkets", "market", "markets", "store", "stores", "grocery", "groceries", "shop", "co", "corp", "company")

    /**
     * 0.9 for the same letters spaced differently, with a trailing filler word on either side set aside (Overture's "KeyFood", Apple's "Key Food",
     * Bing's "Key Food Supermarkets"); 0.5 when one name is the other plus
     * words that only name the branch (Bing's "Key Food Upper West Side", "D'Agostino at 91st Street", "Citarella Gourmet Market";
     * Overture's "Gristedes Supermarkets 056") and none of [PART_WORDS]; else 0. [evaluate] takes the 0.5 only with the same
     * street address within [BRANCH_MAX_M]: open-data names and the hosts' names of one store differ like this.
     */
    fun branchNameScore(placeName: String, candidateName: String): Double {
        val p = normalizeName(placeName).split(' ').filter { it.isNotEmpty() }
        val c = normalizeName(candidateName).split(' ').filter { it.isNotEmpty() }
        if (p.isEmpty() || c.isEmpty() || p == c) return 0.0
        // Words that only say what kind of shop it is, set aside from the END of either name before the letters are compared ("Key Food Supermarkets").
        fun core(t: List<String>) = t.dropLastWhile { it in TRAILING_FILLER }.ifEmpty { t }
        val sp = core(p); val sc = core(c)
        if (sp != sc && sp.joinToString("") == sc.joinToString("") && sp.joinToString("").length >= 4) return 0.9
        val (short, long) = if (p.size <= c.size) p to c else c to p
        if (short.size == long.size || long.subList(0, short.size) != short || short.joinToString("").length < 4) return 0.0
        return if (long.drop(short.size).none { it in PART_WORDS }) 0.5 else 0.0
    }

    private val TOLL_FREE = Regex("^8(00|33|44|55|66|77|88)")

    /** The same phone line: the last 9 digits agree (a "+1" or "+33" prefix and a leading 0 drop out), never a North American
     *  toll-free number, which a chain lists on every branch. */
    fun samePhone(a: String?, b: String?): Boolean {
        fun line(s: String?): String? {
            val d = s?.filter { it.isDigit() } ?: return null
            if (d.length < 9) return null
            val nanp = if (d.length == 11 && d[0] == '1') d.substring(1) else d
            if (nanp.length == 10 && TOLL_FREE.containsMatchIn(nanp)) return null
            return d.takeLast(9)
        }
        val la = line(a) ?: return false
        return la == line(b)
    }

    fun evaluate(place: Place, c: ParsedPlace): Result {
        val dist = c.location?.let { place.location.distanceTo(it) }
        // The street key leaves out the city, so "100 Main St" matches in every town: an address
        // match only counts within a few km (a campus or mall is hundreds of meters across).
        // The same local phone number is the same evidence as the street address: an open-data point can sit
        // hundreds of meters off the store (Overture's was 969 m off a restaurant).
        // A match farther than [RowReach.MAX_M] is another place of that name, whatever the street or phone say.
        val addr = (sameStreet(place.address, c.address) || samePhone(place.phone, c.phone)) && (dist == null || dist <= minOf(MAX_ADDRESS_DISTANCE_M, RowReach.MAX_M))
        val near = dist != null && dist <= MAX_DISTANCE_M
        val ns = nameScore(place.name, c.name).takeIf { it > 0.0 }
            ?: branchNameScore(place.name, c.name).takeIf { it >= 0.9 || (addr && dist != null && dist <= BRANCH_MAX_M) } ?: 0.0
        if (ns == 0.0 || !(addr || near)) return Result(false, 0.0, ns, addr, dist)
        val loc = if (addr) 1.0 else 1.0 - dist!! / (2 * MAX_DISTANCE_M)
        return Result(true, 0.6 * ns + 0.4 * loc, ns, addr, dist)
    }

    /** The accepted candidate with the highest confidence, or null when none is the place. */
    fun best(place: Place, candidates: List<ParsedPlace>): Pair<ParsedPlace, Result>? =
        candidates.map { it to evaluate(place, it) }.filter { it.second.accepted }.maxByOrNull { it.second.confidence }
}
