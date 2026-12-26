package app.vela.core.data

import app.vela.core.config.Calibration
import app.vela.core.config.CalibrationStore

/**
 * The limits Vela keeps with the community services it asks (Overpass, FOSSGIS OSRM and
 * Valhalla, Transitous, Nominatim), as the fleet runs them: compiled defaults, each overridable
 * from the signed calibration (SPEC 11, Community services). Every dial is clamped and a value
 * that is not a number is the default, so a bad push can neither flood a service nor stop a
 * feature that needs it. A switch is on at 0.5 and above.
 */
object OpenServiceDials {
    /** Where the dials and addresses come from: the adopted bundle. A test swaps it. */
    @Volatile internal var source: () -> Calibration = { CalibrationStore.latest }

    private fun Calibration.dial(key: String, def: Double): Double = tune(key, def).takeIf { it.isFinite() } ?: def
    private fun Calibration.switch(key: String): Boolean = dial(key, 0.0) >= 0.5

    // Compiled defaults that :app reads, kept here so the dial and the constant cannot disagree.
    const val TRANSIT_LINE_CELLS = 24
    const val TRANSIT_LINE_CONCURRENCY = 3
    const val TRANSIT_STOPS_MIN_ZOOM = 15.0
    const val BIKE_SHARE_REFRESH_MS = 60_000L
    const val BIKE_SHARE_GROUPS_MS = 10 * 60_000L
    const val NOMINATIM_GAP_MS = 0L

    // --- Overpass ---------------------------------------------------------------------------

    /** `overpassOff`: no Overpass request is made; every caller sees a failed fetch. */
    fun overpassOff(c: Calibration = source()): Boolean = c.switch("overpassOff")

    /** How long Overpass is left alone after every mirror refused. Dial `overpassCooldownSec`,
     *  0 (no cooldown) to 3600. */
    fun overpassCooldownMs(c: Calibration = source()): Long =
        (c.dial("overpassCooldownSec", OverpassEndpoints.COOLDOWN_SEC.toDouble()).coerceIn(0.0, 3600.0) * 1000).toLong()

    /** The mirrors in the order they are tried (field `overpassMirrors`). */
    fun overpassMirrors(c: Calibration = source()): List<String> = c.overpassMirrors.ifEmpty { OverpassEndpoints.ENDPOINTS }

    // --- FOSSGIS OSRM and Valhalla ----------------------------------------------------------

    /** `openRouterOff` (or the adb-only `openRouterDown`): the open router's route requests answer
     *  nothing, so a route comes from Google or the downloaded region (SPEC 4.1). */
    fun openRouterOff(c: Calibration = source()): Boolean = RouterTestHooks.openRouterDown || c.switch("openRouterOff")

    /** The most tries an OSRM route request makes. Dial `osrmTries`, 1 to 3. */
    fun osrmTries(c: Calibration = source()): Int = c.dial("osrmTries", RouteGeometry.OSRM_TRIES.toDouble()).coerceIn(1.0, 3.0).toInt()

    /** Tries of a planning Valhalla route (a reroute makes one). Dial `valhallaTries`, 1 to 3. */
    fun valhallaTries(c: Calibration = source()): Int = c.dial("valhallaTries", ValhallaRouter.TRIES.toDouble()).coerceIn(1.0, 3.0).toInt()

    /** OSRM's server (field `osrmBaseUrl`); a path per backend follows it. */
    fun osrmBase(c: Calibration = source()): String = c.osrmBaseUrl

    /** Valhalla's server (field `valhallaBaseUrl`); `/route`, `/trace_route` and
     *  `/trace_attributes` follow it. */
    fun valhallaBase(c: Calibration = source()): String = c.valhallaBaseUrl

    // --- Transitous -------------------------------------------------------------------------

    /** `transitousOff`: no Transitous request is made; each caller sees a failed one. */
    fun transitousOff(c: Calibration = source()): Boolean = c.switch("transitousOff")

    /** Transitous's server (field `transitousBaseUrl`); `/api/...` follows it. */
    fun transitousBase(c: Calibration = source()): String = c.transitousBaseUrl

    /** Transit line cells a view takes. Dial `transitLineCells`, 4 to 48. */
    fun transitLineCells(c: Calibration = source()): Int = c.dial("transitLineCells", TRANSIT_LINE_CELLS.toDouble()).coerceIn(4.0, 48.0).toInt()

    /** Transit line cells asked at once. Dial `transitLineConcurrency`, 1 to 6. */
    fun transitLineConcurrency(c: Calibration = source()): Int =
        c.dial("transitLineConcurrency", TRANSIT_LINE_CONCURRENCY.toDouble()).coerceIn(1.0, 6.0).toInt()

    // The piece rules for transit lines (SPEC 8, Lines on the map). Each is on by default; a cell
    // kept on the phone that was parsed under other values is fetched again.

    /** `transitLinePieces`: one piece per line and stop pair, in a cell and across a view's cells
     *  (`Transitous.pickPieces`). 0 draws every pattern's piece. */
    fun transitLinePieces(c: Calibration = source()): Boolean = c.dial("transitLinePieces", 1.0) >= 0.5

    /** `transitLineDetour`: a piece far longer than its stops' distance is cut down to the stretch
     *  between them, or drawn straight (metro) or left out (trains). 0 draws it as sent. */
    fun transitLineDetour(c: Calibration = source()): Boolean = c.dial("transitLineDetour", 1.0) >= 0.5

    /** The times the straight line between a piece's ends it may run. Dial `transitLineDetourX`,
     *  1.2 to 10. */
    fun transitLineDetourX(c: Calibration = source()): Double =
        c.dial("transitLineDetourX", app.vela.core.data.transit.Transitous.DETOUR_X).coerceIn(1.2, 10.0)

    /** Meters a piece may run beyond that. Dial `transitLineDetourM`, 0 to 5000. */
    fun transitLineDetourM(c: Calibration = source()): Double =
        c.dial("transitLineDetourM", app.vela.core.data.transit.Transitous.DETOUR_M).coerceIn(0.0, 5000.0)

    /** How near the track a too-long piece is cut down to must pass its stops. Dial
     *  `transitLineCutM`, 0 to 200; 0 never cuts. */
    fun transitLineCutM(c: Calibration = source()): Double =
        c.dial("transitLineCutM", app.vela.core.data.transit.Transitous.CUT_M).coerceIn(0.0, 200.0)

    /** `transitLineTurnBack`: a point where a piece turns back on itself is dropped. 0 keeps it. */
    fun transitLineTurnBack(c: Calibration = source()): Boolean = c.dial("transitLineTurnBack", 1.0) >= 0.5

    /** The turn in degrees above which a point is a turn-back. Dial `transitLineTurnBackDeg`,
     *  120 to 179. */
    fun transitLineTurnBackDeg(c: Calibration = source()): Double =
        c.dial("transitLineTurnBackDeg", app.vela.core.data.transit.Transitous.TURN_BACK_DEG).coerceIn(120.0, 179.0)

    /** The zoom transit stops are fetched from. Dial `transitStopsMinZoom`, 15 to 18: the stop
     *  layer draws from 15, so a lower value would only ask for stops nobody sees. */
    fun transitStopsMinZoom(c: Calibration = source()): Double = c.dial("transitStopsMinZoom", TRANSIT_STOPS_MIN_ZOOM).coerceIn(15.0, 18.0)

    /** `stationNameMatch`: stations from two feeds join on the looser name test, and an intercity
     *  stop named for its city joins its station, as well as on an equal station key or a shared
     *  station code (SPEC 8, Stops and boards). 0 leaves the key and the code. On by default. */
    fun stationNameMatch(c: Calibration = source()): Boolean = c.dial("stationNameMatch", 1.0) >= 0.5

    /** `departureTwins`: a run two transit feeds list is one row on a station's board
     *  (`Transitous.withoutTwins`, SPEC 8, Stops and boards). On by default; 0 lists each feed's
     *  copy. */
    fun departureTwins(c: Calibration = source()): Boolean = c.dial("departureTwins", 1.0) >= 0.5

    /** `osmStations`: station stops join the OSM station a loaded station table places them in,
     *  and the map draws one icon per OSM station complex under OSM's name (SPEC 8, Stations from
     *  OSM). Off by default. */
    fun osmStations(c: Calibration = source()): Boolean = c.switch("osmStations")

    /** How close the outlines of two OSM stations whose names say one station must be for them to
     *  be one icon. Dial `osmComplexM`, 0 to 400. */
    fun osmComplexM(c: Calibration = source()): Double =
        c.dial("osmComplexM", app.vela.core.data.transit.OsmStations.COMPLEX_M).coerceIn(0.0, 400.0)

    /** How often the bike-share stations around the view are asked again. Dial
     *  `bikeShareRefreshSec`, 30 to 600. */
    fun bikeShareRefreshMs(c: Calibration = source()): Long =
        (c.dial("bikeShareRefreshSec", BIKE_SHARE_REFRESH_MS / 1000.0).coerceIn(30.0, 600.0) * 1000).toLong()

    /** How long the bike-share systems found around the view or a trip are kept. Dial
     *  `bikeShareGroupsMin`, 5 to 120. */
    fun bikeShareGroupsMs(c: Calibration = source()): Long =
        (c.dial("bikeShareGroupsMin", BIKE_SHARE_GROUPS_MS / 60_000.0).coerceIn(5.0, 120.0) * 60_000).toLong()

    // --- Open-data readers -------------------------------------------------------------------

    /** The address an open-data reader asks: [url], or what the longest matching start in
     *  `openDataUrls` turns it into. Null when the bundle stopped that address; the reader then
     *  answers as it does when its server fails. */
    fun openDataUrl(url: String, c: Calibration = source()): String? {
        val (from, to) = c.openDataUrls.entries
            .filter { (k, _) -> url.startsWith(k) && (url.length == k.length || url[k.length] in "/?&#") }
            .maxByOrNull { it.key.length } ?: return url
        return if (to.isEmpty()) null else to + url.substring(from.length)
    }

    // --- Nominatim --------------------------------------------------------------------------

    /** `nominatimOff`: no reverse lookup is made; each caller sees a failed one. */
    fun nominatimOff(c: Calibration = source()): Boolean = c.switch("nominatimOff")

    /** The least time between two reverse lookups on this phone ([NominatimGate]). Dial
     *  `nominatimGapMs`: 0, the default, spaces nothing; any value above 0 is 1000 to 10000, since
     *  Nominatim's policy is one request a second at most. */
    fun nominatimGapMs(c: Calibration = source()): Long {
        val v = c.dial("nominatimGapMs", NOMINATIM_GAP_MS.toDouble())
        return if (v <= 0.0) 0L else v.coerceIn(1000.0, 10_000.0).toLong()
    }
}
