package app.vela.core.fuel

import app.vela.core.model.Place
import app.vela.core.model.distanceTo
import java.text.Normalizer

/**
 * Decides which GasBuddy station, if any, is the gas station on the page: the same name (words like "Gas
 * Station" aside) and the same street address, or at most [MAX_DISTANCE_M] apart. Nothing is accepted
 * farther away even when the street matches. When two fit about equally well the answer is none: a wrong
 * price is worse than no price.
 */
object FuelStationMatcher {
    const val MAX_DISTANCE_M = 80.0
    /** Best must beat the runner-up by this much confidence, else the match is ambiguous. */
    const val AMBIGUITY_MARGIN = 0.1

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

    private val DBA = Regex("""(?i)^.*\b(?:d/b/a|dba|doing business as)\b[\s.:,-]*""")
    private val TRAILING_LEGAL = Regex("""(?i)[\s,]+(?:llc|l\.l\.c\.?|inc\.?|incorporated|ltd\.?|limited|corp\.?|corporation|co\.?)$""")

    /** The name a business trades under: "X Dba Y" is "Y", and a closing legal form (LLC, Inc) goes. */
    private fun trading(name: String): String {
        var s = name.trim()
        DBA.find(s)?.let { m -> s.substring(m.range.last + 1).trim().takeIf { it.isNotEmpty() }?.let { s = it } }
        while (true) {
            val t = TRAILING_LEGAL.replace(s, "").trim().trimEnd(',')
            if (t == s || t.isEmpty()) break
            s = t
        }
        return s
    }

    private fun normalizeName(s: String): String {
        val t = MARKS.replace(Normalizer.normalize(trading(s).lowercase(), Normalizer.Form.NFD), "")
            .replace(PAREN, " ").replace("&", " and ").replace("'", "").replace("’", "")
        return NON_ALNUM.split(t).filter { it.isNotEmpty() && it !in DROP }.joinToString(" ")
    }

    /** House number plus street name up to its suffix ("620 g st"), or null without a number. */
    private fun streetKey(address: String?): String? {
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

    private fun sameAddress(a: String?, b: String?): Boolean {
        val ka = streetKey(a) ?: return false
        return ka == streetKey(b)
    }

    /** 1.0 for equal names, 0.75 when the station's is a shortened form of the place's (two words or more), else 0. */
    private fun nameScore(place: String, station: String): Double {
        val p = place.split(' ').filter { it.isNotEmpty() }
        val c = station.split(' ').filter { it.isNotEmpty() }
        if (p.isEmpty() || c.isEmpty()) return 0.0
        if (p == c) return 1.0
        return if (c.distinct().size >= 2 && p.containsAll(c) && c.size >= 0.6 * p.size) 0.75 else 0.0
    }

    private val GENERIC = setOf("gas", "station", "fuel", "fuels", "petrol", "gasoline", "service", "services")

    private fun key(name: String): String {
        val words = normalizeName(name).split(' ').filter { it.isNotEmpty() }
        return words.filter { it !in GENERIC }.ifEmpty { words }.joinToString(" ")
    }

    private class Scored(val station: FuelStation, val confidence: Double, val addressMatch: Boolean)

    private fun score(place: Place, s: FuelStation): Scored? {
        val ns = nameScore(key(place.name), key(s.name)).takeIf { it > 0.0 } ?: return null
        val dist = s.location?.let { place.location.distanceTo(it) }
        if (dist != null && dist > MAX_DISTANCE_M) return null
        val addr = sameAddress(place.address, s.address)
        if (!addr && dist == null) return null
        val loc = if (addr) 1.0 else 1.0 - dist!! / (2 * MAX_DISTANCE_M)
        return Scored(s, 0.6 * ns + 0.4 * loc, addr)
    }

    /** The station that is [place], or null when none fits or the two best fit about equally well. A street match settles a tie that distance alone cannot. */
    fun match(place: Place, stations: List<FuelStation>): FuelStation? {
        val scored = stations.mapNotNull { score(place, it) }.sortedByDescending { it.confidence }
        val best = scored.firstOrNull() ?: return null
        val rival = scored.drop(1).firstOrNull { !(best.addressMatch && !it.addressMatch) } ?: return best.station
        return if (best.confidence - rival.confidence < AMBIGUITY_MARGIN) null else best.station
    }
}
