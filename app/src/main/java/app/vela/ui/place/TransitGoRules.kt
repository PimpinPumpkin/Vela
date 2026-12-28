package app.vela.ui.place

import app.vela.core.model.TransitStep

/** Pure rules of the started transit trip (SPEC 8): the time left and the next ride's live state. */

/** The time left to the arrival "1 hr 15 min", "45 min", "2 hr"; null with no arrival clock. */
internal fun goRemainingText(nowSec: Long, arrivalEpochSec: Long?): String? {
    val arr = arrivalEpochSec ?: return null
    val mins = ((arr - nowSec + 30L) / 60L).coerceAtLeast(0L).toInt()
    val h = mins / 60
    val m = mins % 60
    return when {
        h == 0 -> "$m min"
        m == 0 -> "$h hr"
        else -> "$h hr $m min"
    }
}

internal enum class GoState { SCHEDULED, ON_TIME, DELAYED, EARLY, CANCELED }

/** [minutes] is the size of the delay or lead when known; [timeText] the clock to show beside the state. */
internal data class GoStatus(val state: GoState, val minutes: Int?, val timeText: String?)

private val DELAY_TEXT = Regex("""^\s*(\d+)\s*min\w*\s+(late|early)""", RegexOption.IGNORE_CASE)

/** The live state of a ride from the feed's own fields: a cancelled call, the realtime delay in minutes, else
 *  the feed's "N min late/early" text; no live data reads SCHEDULED. Nothing is invented. */
internal fun goStatus(step: TransitStep?): GoStatus? {
    val s = step ?: return null
    if (s.line == null) return null
    val stop = s.boardStop
    val clock = stop?.timeText ?: s.departText
    if (stop?.canceled == true) return GoStatus(GoState.CANCELED, null, clock)
    val dm = stop?.delayMin
    if (stop?.realtime == true && dm != null) {
        val st = when { dm > 0 -> GoState.DELAYED; dm < 0 -> GoState.EARLY; else -> GoState.ON_TIME }
        return GoStatus(st, if (dm == 0) null else kotlin.math.abs(dm), clock)
    }
    val m = s.delayText?.let { DELAY_TEXT.find(it) }
    if (m != null) {
        val n = m.groupValues[1].toIntOrNull() ?: 0
        val late = m.groupValues[2].equals("late", ignoreCase = true)
        return GoStatus(if (n == 0) GoState.ON_TIME else if (late) GoState.DELAYED else GoState.EARLY, n.takeIf { it > 0 }, clock)
    }
    return GoStatus(GoState.SCHEDULED, null, clock)
}

/** The ride the status strip is about: the first ride at or after the guided step, else null. */
internal fun goNextRideIndex(steps: List<TransitStep>, from: Int): Int? =
    (from.coerceAtLeast(0)..steps.lastIndex).firstOrNull { steps[it].line != null }

private val STATED_DISTANCE = Regex("""^\s*([\d.,]+)\s*(ft|feet|mi|miles?|km|m)\b""", RegexOption.IGNORE_CASE)

/** A walk leg's stated distance in meters from the feed's text ("118 ft", "0.3 mi", "250 m", "1,2 km"), or null when it reads otherwise. */
internal fun goStatedMeters(text: String?): Double? {
    val m = STATED_DISTANCE.find(text.orEmpty()) ?: return null
    val raw = m.groupValues[1]
    val v = (if (',' in raw && '.' !in raw && raw.length - raw.indexOf(',') <= 3) raw.replace(',', '.') else raw.replace(",", "")).toDoubleOrNull() ?: return null
    return when (m.groupValues[2].lowercase()) {
        "ft", "feet" -> v * 0.3048
        "mi", "mile", "miles" -> v * 1609.344
        "km" -> v * 1000.0
        else -> v
    }
}

/** A fetched walk route is drawn only when it is at most 1.5x the leg's stated distance; with no stated distance it is accepted. */
internal fun goRouteAccepted(routeM: Double, statedM: Double?): Boolean = statedM == null || routeM <= statedM * 1.5

private val ONTO_STREET = Regex("""\b(?:onto|on)\s+(.+?)\s*$""", RegexOption.IGNORE_CASE)

/** The street a walk instruction enters ("Turn right onto Elm St" gives "Elm St"), or null when it names none. */
internal fun goStreetFromInstruction(text: String?): String? = ONTO_STREET.find(text.orEmpty())?.groupValues?.get(1)?.takeIf { it.isNotBlank() }
