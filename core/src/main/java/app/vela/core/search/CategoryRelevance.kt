package app.vela.core.search

import app.vela.core.model.Place

/**
 * Keeps a fuel search to fuel stations.
 *
 * Google answers "Gas station" over a tight window with whatever it matches on the words: an oil
 * and natural gas company, a corporate office with "Petroleum" in its name, a convenience store.
 * Its own app lists the real stations first, but the search list here is ordered nearest first
 * (SearchParser), so those near-misses led the list wherever one stood closer than a station.
 *
 * The test is the place's CATEGORY (the reply carries it in the request language), never its name:
 * a name that says "Petroleum" or "Gas" is exactly what misleads. A live price (`fuelPrice`, only
 * stations carry one) also counts. A reply with no fuel station in it at all is returned as it
 * came, so a language whose fuel word is missing here keeps today's behavior instead of an empty
 * list. Every other query is untouched.
 */
object CategoryRelevance {
    private val FUEL_QUERIES = setOf(
        "gas station", "gas stations", "petrol station", "petrol stations", "fuel station",
        "fuel stations", "filling station", "gas", "petrol", "fuel", "gasoline",
    )

    /** A fuel station's category in the languages the app ships. English words are whole words, so
     *  "Petroleum product supplier" and "Oil & natural gas company" do not pass. */
    private val FUEL_CATEGORY = Regex(
        """\bgas stations?\b|\bgas bar\b|\bgasoline\b|\bpetrol\b|\bfuel (station|stop)\b|\bfilling station\b|\btruck stop\b|""" +
            """gasolin|benzin|benzyn|bensin|tankstell|tankstation|station-service|stacja paliw|carburant|""" +
            """estación de servicio|stazione di servizio|""" +
            """бензин|заправ|азс|加油|ガソリン|給油|주유|דלק|paliw""",
        RegexOption.IGNORE_CASE,
    )

    fun isFuelQuery(query: String): Boolean = query.trim().lowercase() in FUEL_QUERIES

    fun isFuelStation(p: Place): Boolean =
        p.fuelPrice != null || (p.category?.let { FUEL_CATEGORY.containsMatchIn(it) } == true)

    /** [places] for [query]: only the fuel stations when the query asks for them and the reply holds
     *  at least one, else [places] unchanged. Order is kept. */
    fun refine(query: String, places: List<Place>): List<Place> {
        if (!isFuelQuery(query)) return places
        val stations = places.filter(::isFuelStation)
        return if (stations.isEmpty()) places else stations
    }
}
