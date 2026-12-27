package app.vela.core.nav

import app.vela.core.model.Maneuver

/** The one or two roads a route is named by ("4th St and F St"), for a route whose router names none. */
object ViaRoads {
    /** A second road counts from this share of the way (measured on Google's walks: 4th St with F St at 30 percent; K St at 12 percent is not named). */
    private const val SECOND_SHARE = 0.2

    /** Joins two road names in the app's language; set by the app, the English form stands in for unit tests. */
    @Volatile var joiner: ((String, String) -> String)? = null

    /** The longest named road, and the second longest with it when it is a good part of the way, in the order they come. */
    fun of(maneuvers: List<Maneuver>): String? {
        val byRoad = LinkedHashMap<String, Double>()
        for (m in maneuvers) m.road?.takeIf { it.isNotBlank() }?.let { byRoad[it] = (byRoad[it] ?: 0.0) + m.distanceMeters }
        val longest = byRoad.entries.sortedByDescending { it.value }.take(2)
        val total = maneuvers.sumOf { it.distanceMeters }
        val named = longest.filterIndexed { i, e -> i == 0 || e.value >= SECOND_SHARE * total }.map { it.key }
        val roads = byRoad.keys.filter { it in named }
        if (roads.size < 2) return roads.firstOrNull()
        return joiner?.invoke(roads[0], roads[1]) ?: "${roads[0]} and ${roads[1]}"
    }
}
