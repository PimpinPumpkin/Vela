package app.vela.core.search

import app.vela.core.model.Place
import app.vela.core.util.PlaceNames

/** The chain a search is for, read off its results: a name [MIN] or more of them share. */
object ChainName {
    const val MIN = 3

    /** [name], as words, and whether the query [goesOn] after it ("starbucks open now"). */
    data class Typed(val name: List<String>, val goesOn: Boolean)

    /** The shared name [query] is, starts with, or is one or two letters off, else null. Names are
     *  compared whole ("burger king") and with their describing words aside ("Starbucks Coffee
     *  Company" is "starbucks"). */
    fun typed(query: String, places: List<Place>): Typed? {
        val typed = PlaceNames.tokens(query)
        if (typed.isEmpty() || places.size < MIN) return null
        val counts = HashMap<List<String>, Int>()
        for (p in places) {
            val whole = PlaceNames.tokens(p.name)
            for (n in setOf(whole, whole.filterNot { it in PlaceNames.GENERIC })) if (n.isNotEmpty()) counts.merge(n, 1, Int::plus)
        }
        val chains = counts.filterValues { it >= MIN }.entries.sortedWith(compareByDescending<Map.Entry<List<String>, Int>> { it.key.size }.thenByDescending { it.value }).map { it.key }
        chains.firstOrNull { it.size <= typed.size && typed.subList(0, it.size) == it }?.let { return Typed(it, typed.size > it.size) }
        val text = typed.joinToString("")
        return chains.firstOrNull { n -> n.size == typed.size && n.joinToString("").let { SoundsLike.edits(it, text) <= slips(it.length) } }?.let { Typed(it, false) }
    }

    /** Letters a typed name of [length] may be off: none in a short one, where a letter makes
     *  another name ("Ross", "Moss"). */
    private fun slips(length: Int): Int = when { length >= 8 -> 2; length >= 6 -> 1; else -> 0 }
}
