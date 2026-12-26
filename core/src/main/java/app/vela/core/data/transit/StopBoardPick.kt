package app.vela.core.data.transit

import app.vela.core.model.LatLng
import app.vela.core.model.StopDepartures
import app.vela.core.model.distanceTo

/**
 * Which of several stops of one name a place is: one rule for the open feed and for the operators' own lists ([best]). The stand's letter first
 * ("Euston Station (Stop E)"), then the full name, then the words in common, then the distance.
 *
 * The open feed's service folds every stop of the same name into the answer for any one of them: stop E of Euston, asked alone, was answered with the 73, 390
 * and N5 of the stands across the road and neither of its own two lines, and Baker Street's Underground with 100 buses and no train at 1 am.
 * [query] says what may be in the answer. Pure; StopBoardPickTest.
 */
object StopBoardPick {
    /** "(Stop E)", "- Stand 3", "@ Bay 2" at the end of a name. A direction ("Stop NB") is no stand. */
    private val STAND = Regex("""(?:\(|[-,@]|\s)\s*(?:stop|stand|stance|bay|bstg\.?|steig|bussteig|quai|platform)\s+([\p{L}\p{N}]{1,2})\s*\)?\s*$""", RegexOption.IGNORE_CASE)
    private val DIRECTIONS = setOf("NB", "SB", "EB", "WB")

    /** London's stop codes end in the letter on the pole: 490000077E. */
    private val LONDON_ID = Regex("""490\d{6}([A-Z]{1,2}\d?)$""")

    /** How far a stop without a letter may stand from the place and still be its stand, meters. */
    private const val SAME_SPOT_M = 40.0

    /** The letter or number of the stand [name] ends in, upper case; null when it names none. */
    fun standOf(name: String?): String? = name?.let { STAND.find(it) }?.groupValues?.get(1)?.uppercase()?.takeIf { it !in DIRECTIONS }

    internal fun baseOf(name: String?): String? = if (standOf(name) == null) name else name?.let { STAND.replace(it, "") }

    /** The stand an operator's or feed's stop [id] stands for, where ids say so. */
    fun standOfId(id: String): String? = LONDON_ID.find(id)?.groupValues?.get(1)

    /** The one of [all] that is the place [name]; null when none shares a word with it. */
    fun <T> best(name: String?, all: List<T>, nameOf: (T) -> String?, codeOf: (T) -> String?, meters: (T) -> Double): T? {
        val want = standOf(name)
        val base = baseOf(name)
        fun stand(t: T) = if (want == null) 0 else when (codeOf(t)) { want -> 2; null -> 1; else -> 0 }
        return all.filter { StopBoardMerge.headSim(base, baseOf(nameOf(it))) > 0 }.maxWithOrNull(
            compareBy<T>({ stand(it) }, { StopBoardMerge.sameDestination(base, baseOf(nameOf(it))) }, { StopBoardMerge.headSim(base, baseOf(nameOf(it))) }, { -meters(it) }),
        )
    }

    /** One stand of a stop: its ids (two feeds can both list it), its name and its letter. */
    class Stand(val ids: List<String>, val name: String, val code: String)

    /** The stand the place at ([lat], [lng]) is, or null when its name says none or no stop there is it. */
    fun stand(stops: List<Transitous.MapStop>, lat: Double, lng: Double, name: String?): Stand? {
        val code = standOf(name) ?: return null
        val at = LatLng(lat, lng)
        fun meters(s: Transitous.MapStop) = LatLng(s.lat, s.lon).distanceTo(at)
        fun codeOf(s: Transitous.MapStop) = standOf(s.name) ?: standOfId(s.stopId)
        val fits = stops.filter { s -> StopBoardMerge.sameDestination(baseOf(name), baseOf(s.name)) && (codeOf(s) == code || codeOf(s) == null && meters(s) <= SAME_SPOT_M) }
        val one = best(name, fits, { it.name }, ::codeOf, ::meters) ?: return null
        val twins = fits.filter { codeOf(it) == codeOf(one) && LatLng(it.lat, it.lon).distanceTo(LatLng(one.lat, one.lon)) <= 5.0 }
        return Stand((listOf(one) + twins).map { it.stopId }.distinct(), one.name, code)
    }

    private const val RAIL = "SUBWAY,TRAM,RAIL,SUBURBAN,FUNICULAR,CABLE_CAR,AERIAL_LIFT"

    /** What a departures request adds: with [rail] the answer holds trains, trams and the metro only, with [exact] this stop only. */
    fun query(rail: Boolean, exact: Boolean): String = (if (exact) "&exactRadius=true" else "") + (if (rail) "&mode=$RAIL" else "")

    /** [board] with the stand's letter on every row that names no platform (as Google prints it at a lettered stop). */
    fun lettered(board: StopDepartures, code: String?): StopDepartures = if (code == null) board else
        board.copy(lines = board.lines.map { l -> l.copy(upcoming = l.upcoming.map { if (it.platform == null) it.copy(platform = code) else it }) })

    /** The stops around the last few places asked about: a board is asked again every 30 s, and the operator's half of it needs them too. */
    private val near = LinkedHashMap<String, Pair<Long, List<Transitous.MapStop>>>()

    fun stopsNear(key: String, nowMs: Long = System.currentTimeMillis(), ask: () -> List<Transitous.MapStop>): List<Transitous.MapStop> {
        synchronized(near) { near[key] }?.takeIf { nowMs - it.first in 0..600_000L }?.let { return it.second }
        return ask().also { got -> if (got.isNotEmpty()) synchronized(near) { near.remove(key); near[key] = nowMs to got; if (near.size > 8) near.remove(near.keys.first()) } }
    }
}
