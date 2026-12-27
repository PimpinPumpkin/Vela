package app.vela.core.placedata

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * Which of the other sources may be asked (SPEC 5.9): the person's switches, one per company (Settings > Privacy), and a
 * pushed stop for each. The app sets [allowed] when a switch changes.
 */
object PlaceSources {
    /** The sources whose switch is on. */
    @Volatile var allowed: Set<PlaceDataSource> = PlaceDataSource.entries.toSet()

    /** Where the request paths and the stops come from: the adopted bundle. A test swaps it. */
    @Volatile internal var calibration: () -> Calibration = { CalibrationStore.latest }

    fun on(s: PlaceDataSource): Boolean = s in allowed && !stopped(s)

    /** The ones to ask now. */
    fun now(): Set<PlaceDataSource> = PlaceDataSource.entries.filterTo(LinkedHashSet()) { on(it) }

    private fun stopped(s: PlaceDataSource): Boolean {
        val c = calibration()
        return when (s) {
            PlaceDataSource.APPLE -> c.tune("applePlacesOff", 0.0)
            PlaceDataSource.BING -> c.tune("bingPlacesOff", 0.0)
            PlaceDataSource.DUCKDUCKGO -> c.tune("duckPlacesOff", 0.0)
        } >= 0.5
    }

    /** Whether a pushed path can be used: from the root, printable, and with every one of [parts]. The hosts are compiled in. */
    internal fun usablePath(s: String, parts: List<String> = emptyList()): Boolean =
        s.startsWith("/") && !s.startsWith("//") && s.length <= 1000 && s.all { it.code in 0x21..0x7E } && parts.all { it in s }
}
