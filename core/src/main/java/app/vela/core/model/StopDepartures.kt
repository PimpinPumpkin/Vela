package app.vela.core.model

/**
 * A transit stop's live departure board — what leaves this station/stop soon, the way
 * Google shows it when you open a transit station and tap "See departure board".
 *
 * Parsed KEYLESS from the station's own place page (the same anonymous WebView +
 * `APP_INITIALIZATION_STATE` channel Vela already uses for transit itineraries and
 * photos): the schedule is embedded in the place-details payload, so there's no new
 * endpoint and no login (unlike popular times, which is stripped from anonymous
 * sessions). Calibrated against a live NYC subway-hub capture (2026-07-12).
 */
data class StopDepartures(
    val stationName: String? = null,
    val lines: List<StopDepartureLine> = emptyList(),
    /** IANA zone of the stop (the feed's own `tz`, or the zone Google's time tuples carry); null when unknown. */
    val zoneId: String? = null,
)

/** One line + direction served by the stop (Google lists each direction separately),
 *  with its next few departures and the running frequency. */
data class StopDepartureLine(
    val label: String? = null,        // route short name, "7" / "42" (null when Google omits it)
    val mode: TransitMode = TransitMode.GENERIC,
    val headsign: String? = null,     // direction / destination, "34 St-Hudson Yards"
    val colorHex: String? = null,     // line fill when present
    val headwayText: String? = null,  // running frequency, "20 min" (Google-localized)
    val upcoming: List<StopDeparture> = emptyList(),
    val textColorHex: String? = null, // line text on that fill when the feed or LineColors gives one
    val lineName: String? = null,     // the line's own name ("Yamanote Line") when the feed has one beside a code
    val destination: String? = null,  // headsign reduced to the place ("Ikebukuro (Outer Loop)"), no service type
    val serviceType: String? = null,  // "Local" / "Rapid" / "Express" pulled out of the headsign
) {
    /** What the route filter chips key on: the line's name where it has one, else its code. */
    val lineKey: String get() = lineName ?: label ?: headsign.orEmpty()
}

/** A single upcoming departure: the shown clock time plus its epoch (for a countdown),
 *  flagged [realtime] when Google's live time differs from the timetable. */
data class StopDeparture(
    val clockText: String? = null,    // "4:35 AM" (already localized by Google)
    val epochSec: Long? = null,       // scheduled/real-time departure epoch (seconds)
    val realtime: Boolean = false,
    val tripId: String? = null,       // GTFS trip id (Transitous boards) - keys the stop-timeline fetch
    val wheelchairAccessible: Boolean? = null,  // per-departure accessibility node (Google blob); null when the source carries none
    val crowding: String? = null,     // raw crowding level token ("least", ...) when the source carries one; null otherwise
    val platform: String? = null,     // platform / track as the feed names it; null when the feed has none
    val delayMin: Int? = null,        // live minus timetable, whole minutes (negative = early); null without a live fix
)

/** Quadrant and service initialisms that stay upper case inside a title-cased headsign ("Harbor NW"). */
private val HEADSIGN_KEEP_UPPER = setOf("NE", "NW", "SE", "SW", "LRT", "BRT", "UK", "USA", "II", "III", "HB")

/**
 * A feed headsign that is SHOUTED ("89 ST STATION", "FAIRGROUND") reads like Google's board in title case
 * ("89 St Station", "Fairground"); a headsign with any lower-case letter is already cased by its feed
 * (Japanese-English "Kiyosumi-shirakawa", "34 St-Hudson Yards") and is returned untouched, as is anything with non-Latin letters ("JR山手線"). 
 */
fun displayHeadsign(headsign: String?): String? {
    val h = headsign ?: return null
    if (h.none { it.isLowerCase() } && h.any { it.isUpperCase() } && h.all { !it.isLetter() || it.isUpperCase() }) {
        val out = StringBuilder(h.length)
        var word = StringBuilder()
        fun flush() {
            if (word.isEmpty()) return
            val w = word.toString()
            out.append(
                if (w in HEADSIGN_KEEP_UPPER) w
                // a one-letter prefix and an apostrophe ("O'HARE", "L'ENFANT") capitalises the word after it too
                else w.mapIndexed { i, c ->
                    if (i == 0 || (i == 2 && w[1].code == 39 && w.length > 3)) c.uppercaseChar() else c.lowercaseChar()
                }.joinToString("")
            )
            word = StringBuilder()
        }
        for (c in h) {
            if (c.isLetterOrDigit() || c.code == 39) word.append(c) else { flush(); out.append(c) }
        }
        flush()
        return out.toString()
    }
    return h
}

/** The destination text under a board row: a named line ("Yamanote Line") shows only where it goes
 *  ([destination], the headsign with its service-type prefix split off), a numbered one falls back to the raw
 *  [headsign]; either way a shouted feed text reads in title case ([displayHeadsign]). */
fun boardDestination(named: Boolean, destination: String?, headsign: String?): String? {
    val cased = displayHeadsign(if (named) destination else destination ?: headsign) ?: return null
    if (!named) return cased
    // Google writes "Clockwise" for "(Outer Loop)"; "(Inner Loop)" -> "(Counterclockwise)" follows the same
    // convention but has not been seen in a Google frame yet (check in Tokyo daytime).
    return when {
        cased.endsWith(" (Outer Loop)") -> cased.removeSuffix(" (Outer Loop)") + " (Clockwise)"
        cased.endsWith(" (Inner Loop)") -> cased.removeSuffix(" (Inner Loop)") + " (Counterclockwise)"
        else -> cased
    }
}
