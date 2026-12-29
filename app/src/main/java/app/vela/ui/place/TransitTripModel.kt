package app.vela.ui.place

import app.vela.core.model.TransitItinerary
import app.vela.core.model.TransitStep
import app.vela.core.util.PlaceZone
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** One row of a trip's vertical timeline (the detail page). */
internal enum class TripRowKind { ORIGIN, WALK, BOARD, RIDE, ALIGHT, DEST }

/**
 * A timeline row. [title] is the endpoint or stop name, [time] the clock text as the feed gave it,
 * [step] the leg the row belongs to and [waitMin] (walk rows only) the minutes between the end of the
 * walk and the next vehicle, when both clocks are known.
 */
internal data class TripRow(
    val kind: TripRowKind,
    val title: String? = null,
    val time: String? = null,
    val step: TransitStep? = null,
    val waitMin: Int? = null,
)

private val CLOCK_TEXT = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)(?:[\s  ]*([AaPp])(?:\.?[Mm]\.?|(?!\p{L})))?""")

/** Minutes after midnight from a clock text in any shape the feeds use ("9:40 PM", "9:40 p.m.", "21:40"),
 *  or null when the text holds no time. */
internal fun clockMinutes(text: String?): Int? {
    val m = CLOCK_TEXT.find(text ?: return null) ?: return null
    var h = m.groupValues[1].toInt()
    val min = m.groupValues[2].toInt()
    if (min > 59) return null
    when (m.groupValues[3].lowercase()) {
        "p" -> if (h < 12) h += 12
        "a" -> if (h == 12) h = 0
    }
    return if (h > 23) null else h * 60 + min
}

/** [minutes] after midnight in the phone's own clock: 24 h when [use24], else the locale's short time. */
internal fun formatClock(minutes: Int, use24: Boolean, locale: Locale = Locale.getDefault()): String {
    val t = LocalTime.of((minutes / 60) % 24, minutes % 60)
    val f = if (use24) DateTimeFormatter.ofPattern("HH:mm") else DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withLocale(locale)
    return t.format(f)
}

/** A feed clock text re-set in the phone's clock format; the text unchanged when it holds no time. */
internal fun tripClock(text: String?, use24: Boolean, locale: Locale = Locale.getDefault()): String? =
    clockMinutes(text)?.let { formatClock(it, use24, locale) } ?: text

/** The one duration shape of the transit screens: "55 min" under an hour, "1h 5m" from an hour up ("1h" flat). */
internal fun tripDurationLabel(dur: String?): String? {
    val parts = splitDuration(dur.orEmpty().trim()) ?: return dur?.takeIf { it.isNotBlank() }
    return if (parts.second == "min") "${parts.first} min" else listOf(parts.first, parts.second).filter { it.isNotEmpty() }.joinToString(" ")
}

/** Minutes from the end of the walk to the next vehicle, or null: unknown clocks, or under 2 minutes. */
private fun waitAfterWalk(walkStart: String?, walkedBefore: Int, walk: TransitStep, nextBoard: String?): Int? {
    val start = clockMinutes(walkStart) ?: return null
    val board = clockMinutes(nextBoard) ?: return null
    val walkMin = walkMinutes(walk.durationText.orEmpty())?.toIntOrNull() ?: return null
    var wait = board - (start + walkedBefore + walkMin)
    if (wait < 0) wait += 24 * 60
    return wait.takeIf { it in 2..180 }
}

/** The timeline of [t] from [origin] to [dest]: a walk is one row, a ride is its boarding stop, the
 *  "Ride N stops" expander and its alighting stop. Nothing is invented: a stop the feed does not name
 *  falls back to the line's name, a clock it does not give stays null. */
internal fun tripRows(t: TransitItinerary, origin: String, dest: String): List<TripRow> {
    val rows = ArrayList<TripRow>()
    rows += TripRow(TripRowKind.ORIGIN, origin, t.departureText)
    var lastEnd: String? = t.departureText
    var walked: Int? = 0 // minutes walked since lastEnd; null once a walk's length is unknown
    t.steps.forEachIndexed { i, s ->
        val line = s.line
        if (line == null) {
            val next = t.steps.getOrNull(i + 1)
            val wait = walked?.let { w -> next?.takeIf { it.line != null }?.let { waitAfterWalk(lastEnd, w, s, it.boardStop?.timeText ?: it.departText) } }
            rows += TripRow(TripRowKind.WALK, step = s, waitMin = wait)
            walked = walked?.let { w -> walkMinutes(s.durationText.orEmpty())?.toIntOrNull()?.let { w + it } }
            return@forEachIndexed
        }
        rows += TripRow(TripRowKind.BOARD, s.boardStop?.name ?: s.headsign ?: line.name, s.boardStop?.timeText ?: s.departText, s)
        rows += TripRow(TripRowKind.RIDE, step = s)
        val endTime = s.alightStop?.timeText ?: s.arriveText
        // An unnamed stop mid-trip keeps the line's name; the trip's destination only stands in for the last ride's.
        val lastRide = t.steps.drop(i + 1).none { it.line != null }
        rows += TripRow(TripRowKind.ALIGHT, s.alightStop?.name ?: if (lastRide) dest else line.name, endTime, s)
        lastEnd = endTime
        walked = 0
    }
    rows += TripRow(TripRowKind.DEST, dest, t.arrivalText)
    return rows
}

/** A clock the feed gave, in the phone's format. The text is the stop's own local time, so it wins over the epoch,
 *  which is converted to the trip's zone ([zone], the boarding stop's) when known and to the phone's zone only otherwise.
 *  Null when neither holds anything. */
internal fun feedClock(epoch: Long?, text: String?, use24: Boolean, locale: Locale = Locale.getDefault(), zone: PlaceZone? = null): String? {
    if (clockMinutes(text) != null) return tripClock(text, use24, locale)
    if (epoch != null) {
        val t = zone?.localDateTime(epoch * 1000L)?.toLocalTime()
            ?: java.time.Instant.ofEpochSecond(epoch).atZone(java.time.ZoneId.systemDefault()).toLocalTime()
        return formatClock(t.hour * 60 + t.minute, use24, locale)
    }
    return text?.takeIf { it.isNotBlank() }
}

/** The "Also at" times of a trip's first boarding: each alternative's own boarding clock (its first ride's, the
 *  same moment this row's time is, not when it leaves the origin), at most three, blanks and repeats dropped. */
internal fun alsoAtTimes(also: List<TransitItinerary>, use24: Boolean, locale: Locale = Locale.getDefault()): List<String> =
    also.mapNotNull { a ->
        val ride = a.steps.firstOrNull { it.line != null }
        val boardText = ride?.let { it.boardStop?.timeText ?: it.departText }
        if (clockMinutes(boardText) != null) tripClock(boardText, use24, locale) else feedClock(a.departureEpochSec, a.departureText, use24, locale, tripZone(a))
    }.filter { it.isNotBlank() }.distinct().take(3)

/** The chain of lines [t] rides from its first stop, null for a walk: the rows of the list are told apart by it. */
internal fun chainKey(t: TransitItinerary): String? = t.steps.filter { it.line != null }.takeIf { it.isNotEmpty() }
    ?.let { rides -> rides.joinToString(">") { it.line?.name.orEmpty() } + "@" + rides.first().boardStop?.name.orEmpty() }

/** The rows of the list: every trip, a later run of the same chain as a row of its own (Google's lists 42B at 6:57 and 7:37); only the same vehicle twice is one. */
internal fun transitRows(trips: List<TransitItinerary>): List<TransitItinerary> = trips.distinctBy { t -> chainKey(t)?.let { it + boardEpoch(t) } ?: t }

/** Minutes between a stop's live and its timetable clock, 0 without both. */
private fun lateMin(s: app.vela.core.model.TransitStopTime?): Int {
    val live = clockMinutes(s?.timeText) ?: return 0
    val plan = clockMinutes(s?.scheduledText) ?: return s?.delayMin ?: 0
    return (Math.floorMod(live - plan + 720, 1440) - 720).takeIf { it in -30..180 } ?: 0
}

/** The first vehicle's timetable time. */
internal fun boardPlanned(t: TransitItinerary): Long? = boardEpoch(t)?.minus(lateMin(t.steps.firstOrNull { it.line != null }?.boardStop) * 60L)

/** [t] with its two ends moved by the first and last vehicle's delay: Google prints 6:57 to 7:57, 1 hr 1, for a bus of 6:52 to 7:46 that runs late. */
internal fun withLiveTimes(t: TransitItinerary): TransitItinerary {
    val rides = t.steps.filter { it.line != null }
    val from = t.departureEpochSec; val to = t.arrivalEpochSec
    val first = lateMin(rides.firstOrNull()?.boardStop).coerceAtLeast(0); val last = lateMin(rides.lastOrNull()?.alightStop)
    if (from == null || to == null || (first == 0 && last == 0)) return t
    // The reply may have moved an end already: the walk to the stop and from it then fit the live clocks.
    val walk = t.steps.takeWhile { it.line == null }.sumOf { app.vela.core.data.transit.TransitOrder.minutesOf(it.durationText) }
    val gap = ((boardEpoch(t) ?: from) - from) / 60
    val start = if (gap >= walk + first - 1) from + first * 60L else from
    val end = to + last * 60L
    val min = ((end - start + 30) / 60).toInt()
    if (min <= 0) return t
    return t.copy(
        departureEpochSec = start,
        arrivalEpochSec = end,
        departureText = if (start != from) null else t.departureText,
        arrivalText = if (end != to) null else t.arrivalText,
        durationText = if (min < 60) "$min min" else "${min / 60} hr" + if (min % 60 > 0) " ${min % 60} min" else "",
    )
}

/** When the first vehicle leaves; the trip's own departure is when the walk to it begins. Null without a time. */
internal fun boardEpoch(t: TransitItinerary): Long? {
    val leave = t.departureEpochSec ?: return null
    val ride = t.steps.firstOrNull { it.line != null } ?: return leave
    val board = clockMinutes(ride.boardStop?.timeText ?: ride.departText) ?: return leave
    val from = epochLocal(leave, tripZone(t))
    val wait = Math.floorMod(board - (from.hour * 60 + from.minute), 24 * 60)
    return if (wait > 6 * 60) leave else leave - from.second + wait * 60L
}

/** The other departures of [t]'s first line from the same stop, two at most (the one before and the one after, else the two nearest), whatever they connect to: Google's "Also scheduled at 5:41 PM, 6:02 PM". */
internal fun alsoFrom(all: List<TransitItinerary>, t: TransitItinerary): List<TransitItinerary> {
    fun first(x: TransitItinerary) = x.steps.firstOrNull { it.line != null }?.let { it.line!!.name + "@" + it.boardStop?.name.orEmpty() }
    val key = first(t) ?: return emptyList()
    val own = boardEpoch(t)
    val others = all.filter { it !== t && first(it) == key && boardEpoch(it) != own }.distinctBy { boardEpoch(it) }.sortedBy { boardEpoch(it) ?: Long.MAX_VALUE }
    val before = if (own == null) 0 else others.count { (boardEpoch(it) ?: Long.MAX_VALUE) < own }
    return others.drop((before - 1).coerceIn(0, (others.size - 2).coerceAtLeast(0))).take(2)
}

/** The plain text a shared trip carries: where to, the clock window, the duration, the chain of lines. */
internal fun tripShareText(t: TransitItinerary, dest: String, use24: Boolean, locale: Locale = Locale.getDefault()): String {
    val window = listOfNotNull(
        feedClock(t.departureEpochSec, t.departureText, use24, locale, tripZone(t)), feedClock(t.arrivalEpochSec, t.arrivalText, use24, locale, arrivalZone(t)),
    ).joinToString(" - ")
    val chain = t.steps.mapNotNull { it.line?.name }.joinToString(" > ")
    return listOfNotNull(dest.takeIf { it.isNotBlank() }, listOfNotNull(window.ifEmpty { null }, tripDurationLabel(t.durationText)).joinToString(", ").ifEmpty { null }, chain.ifEmpty { null })
        .joinToString("\n")
}
