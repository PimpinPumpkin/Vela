package app.vela.core.search

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore
import app.vela.core.model.Place
import app.vela.core.util.PlaceNames

/**
 * A search for a chain lists the chain's branches before the other places Google adds to it (SPEC
 * 5.6). Google pads "starbucks" with other coffee shops, and the list is nearest first, so a café
 * 0.2 km away led it, and "navigate to starbucks" went to the café. What the typed name is comes
 * from [QueryNameFilter]: a kind of place ("coffee", "pizza") is left as it is. Words typed or added
 * after the name ("starbucks open now") are set aside when three or more results share the name
 * before them. Both groups keep the order they came in.
 */
object BrandFirst {
    /** Dial `brandFirst`, 0 turns it off. */
    fun on(c: Calibration = CalibrationStore.latest): Boolean = c.tune("brandFirst", 1.0) >= 0.5

    fun order(query: String, places: List<Place>, c: Calibration = CalibrationStore.latest): List<Place> {
        if (!on(c)) return places
        var brand = QueryNameFilter.apply(query, places)
        if (brand.size == places.size) {
            val name = chainTyped(query, places) ?: return places
            brand = QueryNameFilter.apply(name, places)
            if (brand.size == places.size) return places
        }
        val ids = brand.mapTo(HashSet()) { it.featureId ?: it.id }
        return places.partition { (it.featureId ?: it.id) in ids }.let { (own, other) -> own + other }
    }

    /** The name three or more of [places] share, describing words aside, when [query] starts with it
     *  and goes on. */
    private fun chainTyped(query: String, places: List<Place>): String? {
        val typed = PlaceNames.tokens(query)
        return places.map { p -> PlaceNames.tokens(p.name).filterNot { it in PlaceNames.GENERIC } }
            .groupingBy { it }.eachCount()
            .filter { (name, n) -> n >= CHAIN_MIN && name.isNotEmpty() && name.size < typed.size && typed.subList(0, name.size) == name }
            .maxByOrNull { it.value }?.key?.joinToString(" ")
    }

    private const val CHAIN_MIN = 3
}
