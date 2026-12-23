package app.vela.core.search

import app.vela.core.model.Place
import app.vela.core.model.distanceTo

/**
 * A rail station before the bus stop of its name (SPEC 5.6). A list goes by distance, so the bus stop outside a station led it, and
 * Google's autocomplete can name the bus stop and leave the platform out, though the name typed is the station's. Only pairs whose
 * names both hold every typed word change places.
 */
object RailStations {
    private val NON_WORD = Regex("""[^\p{L}\p{N}]+""")
    private val RAIL = Regex("""\b(light rail|rail\w*|subway|metro|trams?|trains?|monorail|streetcar|funicular)\b""", RegexOption.IGNORE_CASE)
    private val STOP = Regex("""\b(bus|transit|stop|terminal|station|platform)\b""", RegexOption.IGNORE_CASE)
    private val STOP_NAME = Regex("""\b(stop|stn|station|terminal|platform|interchange|transit)\b""", RegexOption.IGNORE_CASE)

    /** Places this close with one name in the other are one station. */
    private const val SAME_M = 60.0
    private const val MIN_LETTERS = 3
    private const val MOST_ADDED = 2

    private fun words(s: String) = s.lowercase().split(NON_WORD).filter { it.isNotEmpty() }
    private fun isRail(p: Place) = p.category?.let { RAIL.containsMatchIn(it) } == true
    private fun isOtherStop(p: Place) = p.category?.let { STOP.containsMatchIn(it) && !RAIL.containsMatchIn(it) } == true

    /** Every typed word is a word of [name]; with [half] the last one may still be half typed. */
    private fun carries(typed: List<String>, name: String, half: Boolean): Boolean {
        if (typed.isEmpty()) return false
        val have = words(name)
        return typed.dropLast(1).all { it in have } && have.any { if (half) it.startsWith(typed.last()) else it == typed.last() }
    }

    /** [places], a list for [query], with each rail station moved ahead of the first other stop that answers the name as well. */
    fun first(query: String, places: List<Place>): List<Place> {
        val typed = words(query)
        if (places.size < 2 || typed.isEmpty()) return places
        val out = places.toMutableList()
        for (j in 1 until out.size) {
            val r = out[j]
            if (!isRail(r) || !carries(typed, r.name, half = false)) continue
            val i = (0 until j).firstOrNull { isOtherStop(out[it]) && carries(typed, out[it].name, half = false) } ?: continue
            out.removeAt(j)
            out.add(i, r)
        }
        return out
    }

    private fun stopLike(typed: List<String>, p: Place) = STOP_NAME.containsMatchIn(p.name) && carries(typed, p.name, half = true)

    /** Whether the suggestions answer with a stop named like [term]. They carry no kinds, so one search, which does, is worth asking. */
    fun wantsLookup(term: String, suggested: List<Place>): Boolean = term.trim().length >= MIN_LETTERS && suggested.any { stopLike(words(term), it) }

    /** [suggested] with the rail stations of [found] named like [term] ahead of the first stop of the name, two at most. */
    fun join(term: String, suggested: List<Place>, found: List<Place>): List<Place> {
        fun key(t: String) = t.lowercase().filter { it.isLetterOrDigit() }
        val typed = words(term)
        val at = suggested.indexOfFirst { stopLike(typed, it) }
        if (at < 0) return suggested
        val add = found.filter { f ->
            isRail(f) && carries(typed, f.name, half = true) && suggested.none { s ->
                (f.featureId != null && f.featureId == s.featureId) ||
                    (s.featureId == null || f.featureId == null) && s.location.distanceTo(f.location) < SAME_M && key(f.name).contains(key(s.name))
            }
        }.distinctBy { it.id }.take(MOST_ADDED)
        return if (add.isEmpty()) suggested else suggested.take(at) + add + suggested.drop(at)
    }

    /**
     * The rail stations of past lookups by the text typed, so a name is looked up once however many keys follow: the same text, or a
     * longer one a kept station still answers. An empty answer counts for its own text only. In memory.
     */
    class Kept(private val max: Int = 32) {
        private val map = object : LinkedHashMap<String, List<Place>>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<Place>>?) = size > max
        }

        @Synchronized fun get(term: String): List<Place>? {
            val typed = words(term)
            val k = typed.joinToString(" ")
            map[k]?.let { return it }
            for ((text, hits) in map.entries.toList()) if (k.startsWith(text)) {
                hits.filter { carries(typed, it.name, half = true) }.takeIf { it.isNotEmpty() }?.let { return it }
            }
            return null
        }

        @Synchronized fun put(term: String, found: List<Place>) { map[words(term).joinToString(" ")] = found.filter(::isRail) }
    }
}
